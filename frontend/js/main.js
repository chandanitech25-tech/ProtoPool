import {api} from "./api.js";

const rupees = new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR", maximumFractionDigits: 2});
const FALLBACK_IMAGE = "/assets/equipment-fallback.webp";
const categoryIcons = new Map([
    ["Microcontrollers", "M7 7h10v10H7z M9 4v3m3-3v3m3-3v3M9 17v3m3-3v3m3-3v3M4 9h3m-3 3h3m-3 3h3m10-6h3m-3 3h3m-3 3h3"],
    ["Single Board Computers", "M4 6h16v12H4z M8 10h4v4H8z M15 10h2m-2 4h2M7 4v2m5-2v2m5-2v2"],
    ["Sensors", "M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0 M6.8 6.8a7.3 7.3 0 0 0 0 10.4m10.4-10.4a7.3 7.3 0 0 1 0 10.4M4 4a11.3 11.3 0 0 0 0 16m16-16a11.3 11.3 0 0 1 0 16"],
    ["Motors and Motor Drivers", "M12 12m-5 0a5 5 0 1 0 10 0a5 5 0 1 0 -10 0 M12 3v4m0 10v4M3 12h4m10 0h4"],
    ["Robotics Kits", "M4 8h16v12H4z M12 4v4M10.5 3a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0 M1.5 11v5m21-5v5M8 12h1m6 0h1m-6 4h4"],
    ["3D Printers", "M5 20h14M6 20V5h12v15M6 10h12M10 10v4l2 2 2-2v-4"],
    ["Laboratory Equipment", "M8 3h8m-6 0v6L4 19a1 1 0 0 0 1 1.5h14a1 1 0 0 0 1-1.5L14 9V3M7.5 14h9M10 17h1"],
    ["Prototyping Tools", "M4 7h16v10H4z M7 10h1m3 0h1m3 0h1M7 14h1m3 0h1m3 0h1"]
]);

function element(tag, text, className) {
    const node = document.createElement(tag);
    if (text != null) node.textContent = text;
    if (className) node.className = className;
    return node;
}

function categoryCard(category) {
    const link = element("a", null, "category-link");
    link.href = "/marketplace.html?" + new URLSearchParams({categoryId: category.id});
    const symbol = element("span", null, "category-icon");
    symbol.setAttribute("aria-hidden", "true");
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    svg.setAttribute("viewBox", "0 0 24 24");
    const path = document.createElementNS(svg.namespaceURI, "path");
    path.setAttribute("d", categoryIcons.get(category.name) || "M3 5h7v6H3z M14 5h7v6h-7z M3 15h7v6H3z M14 15h7v6h-7z");
    svg.append(path);
    symbol.append(svg);
    link.append(symbol, element("span", category.name));
    return link;
}

async function loadCategories() {
    const grid = document.getElementById("categories");
    try {
        const categories = await api("/api/v1/categories");
        const preferred = categories.filter(category => categoryIcons.has(category.name));
        const rest = categories.filter(category => !categoryIcons.has(category.name));
        const top = preferred.concat(rest).slice(0, 4);
        grid.replaceChildren(...top.map(categoryCard));
        if (!top.length) grid.append(element("p", "No categories available yet.", "placeholder"));
    } catch {
        grid.replaceChildren(element("p", "Categories could not be loaded. Open the marketplace to try again.", "placeholder"));
    }
}

function equipmentCard(item) {
    const link = element("a", null, "equipment-card");
    link.href = "/equipment.html?" + new URLSearchParams({id: item.id});
    const photo = element("div", null, "equipment-photo");
    const img = element("img");
    img.loading = "lazy";
    let usingFallback = !item.imageUrl;
    if (item.imageUrl) {
        const url = new URL(item.imageUrl, location.origin);
        if (url.origin === location.origin) {
            img.alt = item.sample ? `${item.name} illustrative preview` : `${item.name} equipment photo`;
            img.addEventListener("error", () => {
                if (!usingFallback) {
                    usingFallback = true;
                    img.alt = `${item.name} placeholder illustration`;
                    img.src = FALLBACK_IMAGE;
                }
            }, {once: true});
            img.src = url.href;
        } else {
            usingFallback = true;
        }
    }
    if (usingFallback) {
        img.alt = `${item.name} placeholder illustration`;
        img.src = FALLBACK_IMAGE;
    }
    photo.replaceChildren(img);
    const body = element("div", null, "equipment-body");
    const category = item.sample ? item.categoryName + " · Demo listing" : item.categoryName;
    const ownerLine = item.verifiedOwner ? `${item.location} · Verified owner` : item.location;
    body.append(element("span", category), element("h3", item.name), element("span", ownerLine),
        element("span", rupees.format(item.dailyRate) + " / day", "rate"));
    link.append(photo, body);
    return link;
}

async function loadFeatured() {
    const grid = document.getElementById("featured");
    try {
        const page = await api("/api/v1/equipment?size=4");
        grid.replaceChildren(...page.items.map(equipmentCard));
        if (!page.items.length) {
            const empty = element("div", null, "empty");
            const create = element("a", "List your equipment", "text-link");
            create.href = "/my-equipment.html";
            empty.append(element("h3", "No active listings yet"), element("p", "Verified owners and clubs can publish the first equipment for this catalog."), create);
            grid.append(empty);
        }
    } catch {
        grid.replaceChildren(element("p", "Listings could not be loaded. Visit the catalog to try again.", "placeholder"));
    }
}

async function updateAccountLink() {
    try {
        const session = await api("/api/v1/auth/session");
        if (!session?.authenticated) return;
        const account = document.getElementById("account-link");
        account.href = "/dashboard.html";
        account.textContent = "Workspace";
    } catch {
        // Public navigation stays usable while signed out or offline.
    }
}

loadCategories();
loadFeatured();
updateAccountLink();
