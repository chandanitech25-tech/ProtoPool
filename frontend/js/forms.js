export function message(text, error = false, element = document.querySelector("#notice")) {
    element.classList.toggle("error", error);
    element.textContent = text;
}

export function bindForm(form, submit, feedback = message) {
    form.addEventListener("submit", async event => {
        event.preventDefault();
        if (form.getAttribute("aria-busy") === "true") return;
        const button = event.submitter || form.querySelector('[type="submit"]');
        const label = button.textContent;
        const controls = Array.from(form.elements).filter(control => !control.disabled);
        const values = Object.fromEntries(new FormData(form));
        controls.forEach(control => { control.disabled = true; });
        form.setAttribute("aria-busy", "true");
        button.textContent = "Working…";
        feedback("");
        try {
            await submit(values, button);
        } catch (error) {
            feedback(error.message, true);
        } finally {
            for (const control of controls) control.disabled = false;
            form.removeAttribute("aria-busy");
            button.textContent = label;
        }
    });
}
