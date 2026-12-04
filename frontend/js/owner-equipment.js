import {api, ME} from "./api.js";
import {bindForm, message} from "./forms.js";

const OWNER = "/api/v1/owner/equipment";
const FALLBACK_IMAGE = "/assets/equipment-fallback.webp";
const $ = selector => document.querySelector(selector);
const form = $("#equipment-form");
const currency = new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR"});
let listings = [];
let editing = null;
let ready = false;

function el(tag, text, className) {
    const node = document.createElement(tag);
    if (text !== undefined) node.textContent = text;
    if (className) node.className = className;
    return node;
}

function remember(listing) {
    listings = [listing, ...listings.filter(row => row.id !== listing.id)];
}

async function changeStatus(listing, button) {
    const status = listing.status === "ACTIVE" ? "INACTIVE" : "ACTIVE";
    button.disabled = true;
    button.textContent = "Updating…";
    try {
        const updated = await api(OWNER + "/" + listing.id + "/status", "PATCH", {status, version: listing.version});
        remember(updated);
        message(updated.name + " is now " + updated.status.toLowerCase() + ".");
    } catch (error) {
        message(error.message, true);
        $("#retry").hidden = false;
    } finally {
        renderInventory();
    }
}

function listingRow(listing) {
    const row = el("article", undefined, "inventory-row");
    const image = el("img");
    image.src = listing.imageUrl || FALLBACK_IMAGE;
    image.alt = listing.imageUrl ? listing.name : `${listing.name} placeholder illustration`;
    image.loading = "lazy";
    image.addEventListener("error", () => {
        if (!image.src.endsWith(FALLBACK_IMAGE)) {
            image.src = FALLBACK_IMAGE;
            image.alt = `${listing.name} placeholder illustration`;
        }
    }, {once: true});
    row.append(image);
    const details = el("div");
    details.append(el("h3", listing.name), el("p", [
        listing.categoryName, listing.quantity + (listing.quantity === 1 ? " unit" : " units"),
        currency.format(listing.dailyRate) + " / day"
    ].join(" · ")));
    details.append(el("span", listing.status === "ACTIVE" ? "Active" : "Inactive",
        listing.status === "ACTIVE" ? "tag live" : "tag"));
    if (listing.sample) details.append(el("span", "Development sample", "tag"));
    const actions = el("div", undefined, "actions");
    const edit = el("a", "Edit", "secondary button-link");
    edit.href = "#edit-" + listing.id;
    const stockLink = el("a", "Stock & assets", "secondary button-link");
    stockLink.href = "/inventory.html?equipmentId=" + listing.id + "#stock";
    const toggle = el("button", listing.status === "ACTIVE" ? "Deactivate" : "Activate", "quiet");
    toggle.type = "button";
    toggle.addEventListener("click", () => changeStatus(listing, toggle));
    actions.append(edit, stockLink, toggle);
    row.append(details, actions);
    return row;
}

function renderInventory() {
    const active = listings.filter(item => item.status === "ACTIVE").length;
    $("#active").textContent = active;
    $("#inactive").textContent = listings.length - active;
    $("#units").textContent = listings.reduce((n, item) => n + item.quantity, 0);
    const status = $("#status-filter").value.toUpperCase();
    const visible = listings.filter(item => !status || item.status === status);
    $("#list").replaceChildren(...visible.map(listingRow));
    if (!visible.length) {
        $("#list").append(el("p", listings.length ? "No listings with this status." : "Your first listing will appear here."));
    }
}

function route() {
    if (!ready) return;
    const hash = location.hash;
    const id = /^#edit-(\d+)$/.exec(hash)?.[1];
    editing = id ? listings.find(item => String(item.id) === id) : null;
    const open = Boolean(editing) || hash === "#new";
    $("#inventory").hidden = open;
    $("#editor").hidden = !open;
    $("#add").hidden = open;
    if (!open) {
        if (id) message("Listing not found in your inventory.", true);
        renderInventory();
        return;
    }
    form.reset();
    $("#spec-list").replaceChildren();
    $("#add-spec").disabled = false;
    if (editing) {
        for (const key of ["name", "categoryId", "condition", "brand", "model", "description", "location",
            "quantity", "dailyRate", "deposit", "replacementCost"]) {
            form.elements[key].value = editing[key] ?? "";
        }
        for (const [key, value] of Object.entries(editing.specifications || {})) addSpec(key, value);
    }
    $("#edit-title").textContent = editing ? "Edit equipment" : "Add equipment";
    $("#save").textContent = editing ? "Save changes" : "Publish listing";
    $("#edit-title").focus();
}

function addSpec(name = "", value = "") {
    const row = el("div", undefined, "spec-row");
    const nameLabel = el("label", "Specification name", "field");
    const key = el("input");
    key.value = name;
    key.maxLength = 80;
    key.required = true;
    nameLabel.append(key);
    const valueLabel = el("label", "Value", "field");
    const field = el("textarea");
    field.value = value;
    field.rows = 1;
    field.maxLength = 240;
    field.required = true;
    valueLabel.append(field);
    const remove = el("button", "Remove", "quiet");
    remove.type = "button";
    remove.addEventListener("click", () => {
        row.remove();
        $("#add-spec").disabled = false;
        $("#add-spec").focus();
    });
    row.append(nameLabel, valueLabel, remove);
    $("#spec-list").append(row);
    $("#add-spec").disabled = $("#spec-list").childElementCount >= 32;
    return key;
}

function readSpecs() {
    const specs = new Map();
    for (const row of $("#spec-list").children) {
        const key = row.querySelector("input").value.trim();
        const value = row.querySelector("textarea").value.trim();
        if (!key || !value) throw new Error("Enter a name and value for each specification.");
        if (specs.has(key)) throw new Error("Use each specification name once.");
        specs.set(key, value);
    }
    return Object.fromEntries(specs);
}

$("#add-spec").addEventListener("click", () => addSpec().focus());

bindForm(form, async values => {
    const photo = values.file;
    if (photo?.size && (!["image/png", "image/jpeg"].includes(photo.type) || photo.size > 4 * 1024 * 1024)) {
        throw new Error("Choose a JPEG or PNG photo up to 4 MiB.");
    }
    const payload = {
        name: values.name.trim(), categoryId: Number(values.categoryId), condition: values.condition,
        brand: values.brand.trim() || null, model: values.model.trim() || null, description: values.description.trim(),
        specifications: readSpecs(), location: values.location.trim(), quantity: Number(values.quantity),
        dailyRate: values.dailyRate, deposit: values.deposit || null, replacementCost: values.replacementCost || null
    };
    const current = editing;
    if (current) payload.version = current.version;
    let saved;
    try {
        saved = await api(current ? OWNER + "/" + current.id : OWNER, current ? "PUT" : "POST", payload);
    } catch (error) {
        if (error.status === 409 || error.status === 0) $("#retry").hidden = false;
        throw error;
    }
    remember(saved);
    let note = current ? "Listing updated." : "Listing published.";
    let uploadFailed = false;
    if (photo?.size) {
        const body = new FormData();
        body.set("file", photo);
        try {
            remember(await api(OWNER + "/" + saved.id + "/image", "POST", body));
        } catch (error) {
            uploadFailed = true;
            note += " Photo upload could not be confirmed. Check the listing before retrying. " + error.message;
        }
    }
    location.hash = "inventory";
    message(note, uploadFailed);
});

$("#status-filter").addEventListener("change", renderInventory);
$("#retry").addEventListener("click", () => location.reload());
window.addEventListener("hashchange", route);
window.addEventListener("pageshow", event => { if (event.persisted) location.reload(); });

async function init() {
    try {
        const profile = await api(ME);
        const applicant = ["OWNER", "CLUB_ADMIN"].includes(profile.role);
        if (!applicant || profile.verificationStatus !== "VERIFIED" || profile.accountStatus !== "ACTIVE") {
            $("#restricted").hidden = false;
            $("#verification").hidden = !applicant;
            return;
        }
        for (const navItem of document.querySelectorAll(".custodian-nav")) {
            navItem.hidden = false;
        }
        const [rows, categories] = await Promise.all([api(OWNER), api("/api/v1/categories")]);
        listings = rows;
        for (const category of categories) form.elements.categoryId.add(new Option(category.name, category.id));
        ready = true;
        route();
    } catch (error) {
        message(error.message, true);
        $("#retry").hidden = false;
    } finally {
        $("#loading").hidden = true;
    }
}
init();
