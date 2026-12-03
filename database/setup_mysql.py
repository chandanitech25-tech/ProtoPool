"""Privately provision or verify ProtoPool's dedicated local MySQL database."""
import argparse
from contextlib import contextmanager
import getpass
import os
from pathlib import Path
import re
import secrets
import shlex
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
ENV = HERE.parent / ".env"
ACCOUNT = "'protopool_app'@'localhost'"


@contextmanager
def connection(user, password):
    # A mode-0600 option file keeps the password out of argv, environment and SQL.
    with tempfile.TemporaryDirectory() as directory:
        options = Path(directory) / "client.cnf"
        quoted = password.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n").replace("\r", "\\r")
        with os.fdopen(os.open(options, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w") as file:
            file.write(f'[client]\npassword="{quoted}"\n')
        cmd = ["mysql", "--defaults-file=" + str(options), "--no-login-paths", "--user=" + user]
        transport = ["--protocol=socket"] if user == "root" else [
            "--protocol=TCP", "--host=127.0.0.1", "--ssl-mode=REQUIRED"]
        def query(sql, xml=False):
            output = ["--xml"] if xml else ["--batch", "--raw", "--skip-column-names"]
            run = subprocess.run(cmd + transport + output, input=sql, capture_output=True, text=True)
            if run.returncode:
                code = re.search(r"ERROR \d+", run.stderr)
                raise SystemExit("MySQL request failed for " + user + ": " + (code[0] if code else "client error"))
            return run.stdout
        yield query


def generated_password(xml):
    # Field names are stable across clients; column order and escaping may differ.
    try:
        row, = ET.fromstring(xml).findall("row")
        fields = {field.get("name"): field.text for field in row.findall("field")}
        if (fields.get("user") == "protopool_app" and fields.get("host") == "localhost"
                and fields.get("generated password")):
            return fields["generated password"]
    except (ValueError, ET.ParseError):
        pass
    raise SystemExit("Unexpected MySQL account creation response. Inspect the account privately.")


def check_grants(lines, require_runtime=False):
    tables = {"protopool.users", "protopool.verification_requests"}
    scopes = tables | {"protopool.*"}
    effective = {table: set() for table in tables}
    for line in lines:
        grant = line.replace("`", "")
        if grant.startswith("GRANT USAGE ON *.* TO ") and "WITH GRANT OPTION" not in grant:
            continue
        match = re.fullmatch(r"GRANT ([A-Z, ]+) ON (\S+) TO .+", grant)
        if (not match or match[2] not in scopes or "WITH GRANT OPTION" in grant
                or not set(match[1].split(", ")) <= {"SELECT", "INSERT", "UPDATE", "DELETE"}):
            sys.exit("Application account has unexpected grants or roles. Review them privately.")
        for table in tables if match[2] == "protopool.*" else [match[2]]:
            effective[table].update(match[1].split(", "))
    if require_runtime and any(not {"SELECT", "INSERT", "UPDATE"} <= rights for rights in effective.values()):
        sys.exit("The runtime account needs SELECT, INSERT and UPDATE on both Phase 2 tables.")


def save_env(password):
    text = (HERE.parent / ".env.example").read_text()
    for key, value in {"DB_PASSWORD": password, "JWT_SECRET": secrets.token_hex(48)}.items():
        text, count = re.subn("^" + key + "=.*$", lambda _: key + "=" + shlex.quote(value), text, flags=re.M)
        if count != 1:
            sys.exit("Invalid environment template: expected exactly one " + key + " assignment.")
    with os.fdopen(os.open(ENV, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w") as file:
        file.write(text)


def configured_password():
    lines = [line.partition("=")[2] for line in ENV.read_text().splitlines() if line.startswith("DB_PASSWORD=")]
    try:
        value, = shlex.split(lines[0]) if len(lines) == 1 else []
    except ValueError:
        sys.exit("Invalid DB_PASSWORD assignment. Check the private file locally.")
    if not value:
        sys.exit("DB_PASSWORD is empty.")
    return value


def check_app(password):
    with connection("protopool_app", password) as app:
        result = app("USE protopool; SELECT DATABASE()='protopool', CURRENT_USER()='protopool_app@localhost';")
        if result.strip() != "1\t1":
            sys.exit("Unexpected MySQL database or effective account.")
        check_grants(app("SHOW GRANTS").splitlines(), require_runtime=True)
        if app((HERE / "check-schema.sql").read_text()).strip():
            sys.exit("MySQL schema differs from baseline. Run the metadata audit to review discrepancies.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="read-only login, grants and schema check using .env")
    args = parser.parse_args()
    if args.check:
        if not ENV.is_file():
            sys.exit("Private .env not found. Run interactive setup first.")
        check_app(configured_password())
        print("Configured app login, grant scope and schema verified.")
        return
    if not sys.stdin.isatty():
        sys.exit("Run setup in your own interactive terminal.")
    with connection("root", getpass.getpass("Local MySQL administrator password: ")) as admin:
        existing = admin("SELECT COUNT(*) FROM mysql.user WHERE User='protopool_app' AND Host='localhost';").strip() == "1"
        if existing:
            check_grants(admin("SHOW GRANTS FOR " + ACCOUNT).splitlines())
        elif os.path.lexists(ENV):
            sys.exit("A private .env already exists. Review it before creating a new database account.")
        discrepancies = admin((HERE / "schema.sql").read_text() + "\n" + (HERE / "check-schema.sql").read_text())
        if discrepancies.strip():
            sys.exit("Existing schema needs a reviewed migration:\n" + discrepancies)
        if not existing:
            password = generated_password(admin("CREATE USER " + ACCOUNT + " IDENTIFIED BY RANDOM PASSWORD;", xml=True))
            save_env(password)
        elif ENV.exists():
            password = configured_password()
        else:
            password = getpass.getpass("Existing protopool_app password: ")
            if not password:
                sys.exit("An application password is required.")
        admin((HERE / "mysql-init.sql").read_text())
        check_app(password)
        if not ENV.exists():
            save_env(password)
    print("Phase 2 schema, app login and grants verified.")


if __name__ == "__main__":
    main()
