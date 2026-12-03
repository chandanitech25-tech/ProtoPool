import {api} from "./api.js";
import {bindForm, message} from "./forms.js";

const form = document.querySelector("form");
const password = form.elements.password;

for (const button of document.querySelectorAll("[data-toggle]")) {
    const input = document.getElementById(button.dataset.toggle);
    button.addEventListener("click", () => {
        const visible = input.type === "password";
        input.type = visible ? "text" : "password";
        button.textContent = visible ? "Hide" : "Show";
        button.setAttribute("aria-pressed", String(visible));
        button.setAttribute("aria-label", button.textContent + " " + input.labels[0].textContent.toLowerCase());
    });
}

if (form.id === "register") {
    const confirm = form.elements.confirmPassword;
    function validatePasswords() {
        const value = password.value;
        const variety = [/[a-z]/, /[A-Z]/, /[0-9]/, /[^A-Za-z0-9]/].filter(pattern => pattern.test(value)).length;
        document.querySelector("#strength").textContent = value.length < 8 ? "Use at least 8 characters." :
            value.length >= 12 && variety >= 3 ? "Password strength · Strong" : "Password strength · Add length and variety.";
        password.setCustomValidity(new TextEncoder().encode(value).length > 72 ? "Use a password of 72 bytes or fewer." : "");
        confirm.setCustomValidity(confirm.value && confirm.value !== value ? "Passwords must match." : "");
    }
    password.addEventListener("input", validatePasswords);
    confirm.addEventListener("input", validatePasswords);
} else {
    const params = new URLSearchParams(location.search);
    if (params.has("session")) message("Please sign in to access your workspace.");
    if (params.has("signed-out")) message("You have signed out.");
}

bindForm(form, async values => {
    const body = {email: values.email.trim(), password: values.password};
    if (form.id === "register") {
        body.fullName = values.fullName.trim();
        if (body.fullName.length < 2) throw new Error("Enter a full name with at least two characters.");
        body.role = values.role;
    }
    await api("/api/v1/auth/" + form.id, "POST", body);
    const next = new URLSearchParams(location.search).get("next");
    const safeNext = next && next.startsWith("/") && !next.startsWith("//") ? next : "/dashboard.html";
    // The dashboard selects the view from the authenticated server profile.
    location.replace(safeNext);
});
