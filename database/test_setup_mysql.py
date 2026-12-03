import os
from pathlib import Path
import secrets
import tempfile
import unittest
from unittest.mock import patch
from xml.etree.ElementTree import Element, SubElement, tostring

import setup_mysql as setup


class SetupTest(unittest.TestCase):
    def test_generated_password_uses_field_names_and_preserves_symbols(self):
        value = secrets.token_urlsafe() + """$&' "< """
        root = Element("resultset")
        row = SubElement(root, "row")
        for name, text in [("host", "localhost"), ("auth_factor", "1"),
                           ("generated password", value), ("user", "protopool_app")]:
            SubElement(row, "field", name=name).text = text
        self.assertTrue(setup.generated_password(tostring(root)) == value)
        with self.assertRaises(SystemExit):
            setup.generated_password("<resultset/>")

    def test_private_env_round_trip_and_no_overwrite(self):
        with tempfile.TemporaryDirectory() as directory:
            env = Path(directory) / ".env"
            value = secrets.token_urlsafe() + """$&' "\\ """
            with patch.object(setup, "ENV", env):
                setup.save_env(value)
                self.assertEqual(os.stat(env).st_mode & 0o777, 0o600)
                self.assertTrue(setup.configured_password() == value)
                with self.assertRaises(FileExistsError):
                    setup.save_env(secrets.token_urlsafe())
                self.assertTrue(setup.configured_password() == value)

    def test_only_database_scoped_runtime_grants_accepted(self):
        setup.check_grants(["GRANT SELECT, INSERT, UPDATE, DELETE ON protopool.* TO app"], require_runtime=True)
        for grant in ["GRANT SELECT ON protopool.* TO app", "GRANT SELECT, INSERT, UPDATE ON *.* TO app",
                      "GRANT CREATE ON protopool.* TO app", "GRANT SELECT ON protopool.users TO app WITH GRANT OPTION"]:
            with self.assertRaises(SystemExit):
                setup.check_grants([grant], require_runtime=True)
