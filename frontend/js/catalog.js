import {api} from "./api.js";
import {mountBookingPanel} from "./booking-panel.js";
import {initStudentNotificationBell} from "./booking-shared.js";

const EQUIPMENT = "/api/v1/equipment";
const WISHLIST = "/api/v1/wishlist";
const FALLBACK_IMAGE = "/assets/equipment-fallback.webp";
const $ = selector => document.querySelector(selector);
const priceFormat = new Intl.NumberFormat("en-IN", {
    style: "currency", currency: "INR", minimumFractionDigits: 0, maximumFractionDigits: 2
});

function make(tag, content, className) {
    const element = document.createElement(tag);
    if (content != null) element.textContent = content;
    if (className) element.className = className;
    return element;
}

function link(label, href, className) {
    const element = make("a", label, className);
    element.href = href;
    return element;
}

function action(label, listener, className = "secondary") {
    const element = make("button", label, className);
    element.type = "button";
    element.addEventListener("click", listener);
    return element;
}

function labelFor(value) {
    return value ? value[0] + value.slice(1).toLowerCase().replaceAll("_", " ") : "";
}

function showState(container, title, description, control) {
    const panel = make("div", null, "content-state");
    panel.append(make("h3", title));
    if (description) panel.append(make("p", description));
    if (control) panel.append(control);
    container.replaceChildren(panel);
}

function skeletons(container, count = 3) {
    const nodes = Array.from({length: count}, () => {
        const tile = make("div", null, "skeleton");
        tile.setAttribute("aria-hidden", "true");
        return tile;
    });
    container.setAttribute("aria-busy", "true");
    container.replaceChildren(...nodes);
}

function renderPhoto(container, item) {
    const image = make("img");
    image.loading = container.id === "detail-photo" ? "eager" : "lazy";
    let usingFallback = !item.imageUrl;
    if (item.imageUrl) {
        try {
            const source = new URL(item.imageUrl, location.origin);
            if (source.origin === location.origin) {
                image.alt = item.sample ? `${item.name} illustrative preview` : `${item.name} equipment photo`;
                image.addEventListener("error", () => {
                    if (!usingFallback) {
                        usingFallback = true;
                        image.alt = `${item.name} placeholder illustration`;
                        image.src = FALLBACK_IMAGE;
                    }
                }, {once: true});
                image.src = source.href;
            } else {
                usingFallback = true;
            }
        } catch {
            usingFallback = true;
        }
    }
    if (usingFallback) {
        image.alt = `${item.name} placeholder illustration`;
        image.src = FALLBACK_IMAGE;
    }
    container.replaceChildren(image);
}

function listingCard(item, wishState = null) {
    const card = make("article", null, "equipment-card");
    const active = item.status === "ACTIVE";
    const content = active ? link("", "/equipment.html?id=" + encodeURIComponent(item.id), "card-link") :
        make("div", null, "card-link");
    if (active) content.setAttribute("aria-label", item.name);
    const photo = make("div", null, "card-photo");
    renderPhoto(photo, item);
    const body = make("div", null, "card-copy");
    body.append(make("p", item.categoryName, "kicker"), make("h3", item.name));
    if (item.sample) body.append(make("p", "Development sample · Illustrative image", "sample-label"));
    body.append(make("p", [labelFor(item.condition), item.location].filter(Boolean).join(" · "), "metadata"));
    body.append(make("p", item.ownerName + (item.verifiedOwner ? " · Verified owner" : ""), "metadata"));
    if (!active) body.append(make("p", "Inactive listing", "sample-label"));
    const price = make("p", priceFormat.format(item.dailyRate), "item-price");
    price.append(make("small", " / day"));
    body.append(price);
    content.append(photo, body);
    card.append(content);
    if (wishState && active) {
        const bar = make("div", null, "card-actions");
        if (wishState.authenticated) {
            let saved = wishState.ids.has(item.id);
            const btn = action(saved ? "Saved in wishlist" : "Save to wishlist", async () => {
                btn.disabled = true;
                try {
                    await api(WISHLIST + "/" + item.id, saved ? "DELETE" : "PUT");
                    saved = !saved;
                    if (saved) wishState.ids.add(item.id);
                    else wishState.ids.delete(item.id);
                    btn.textContent = saved ? "Saved in wishlist" : "Save to wishlist";
                    btn.setAttribute("aria-pressed", String(saved));
                } catch (error) {
                    if (error.status === 401) {
                        location.replace("/login.html?session=expired&next=" + encodeURIComponent(location.pathname + location.search));
                        return;
                    }
                    btn.textContent = "Retry wishlist";
                } finally {
                    btn.disabled = false;
                }
            });
            btn.setAttribute("aria-pressed", String(saved));
            bar.append(btn);
        } else {
            bar.append(link("Sign in to save", "/login.html?next=" + encodeURIComponent(location.pathname + location.search), "secondary"));
        }
        card.append(bar);
    }
    return card;
}

function fact(label, value) {
    const row = make("div", null, "fact");
    row.append(make("dt", label), make("dd", value));
    return row;
}

async function browse() {
    const form = $("#filters");
    const fields = ["q", "categoryId", "location", "condition", "minPrice", "maxPrice"];
    const results = $("#results");
    const sort = $("#sort");
    const category = form.elements.categoryId;
    let sequence = 0;
    let activePage = 0;
    let applied = new URLSearchParams();
    let categoryLoading = false;
    const wishState = {authenticated: false, ids: new Set()};
    let wishReady = false;

    async function loadWishlistIds() {
        if (wishReady) return;
        wishReady = true;
        try {
            const session = await api("/api/v1/auth/session");
            if (!session?.authenticated) {
                wishState.authenticated = false;
                return;
            }
            const saved = await api(WISHLIST);
            wishState.authenticated = true;
            wishState.ids = new Set(saved.map(item => item.id));
        } catch {
            wishState.authenticated = false;
        }
    }

    if (matchMedia("(max-width: 760px)").matches) $("#filter-drawer").open = false;
    async function loadCategories() {
        if (categoryLoading) return;
        categoryLoading = true;
        const selected = category.value || new URLSearchParams(location.search).get("categoryId") || "";
        try {
            const items = await api("/api/v1/categories");
            category.replaceChildren(new Option("All categories", ""));
            for (const item of items) category.add(new Option(item.name, String(item.id)));
            category.value = selected;
            $("#category-error").hidden = true;
        } catch (error) {
            const notice = $("#category-error");
            notice.hidden = false;
            notice.replaceChildren(document.createTextNode("Category list unavailable. "),
                action("Retry categories", loadCategories));
        } finally {
            categoryLoading = false;
        }
    }

    async function load(query) {
        const revision = ++sequence;
        applied = new URLSearchParams(query);
        const request = new URLSearchParams(query);
        request.set("size", "12");
        $("#pages").hidden = true;
        $("#result-count").textContent = "Loading equipment…";
        skeletons(results);
        try {
            await loadWishlistIds();
            const data = await api(EQUIPMENT + "?" + request);
            if (revision !== sequence) return;
            activePage = data.page;
            if (!data.items.length && activePage > 0) {
                changePage(Math.max(0, data.totalPages - 1), true);
                return;
            }
            $("#result-count").textContent = data.totalElements === 1 ? "1 listing" : data.totalElements + " listings";
            if (data.items.length) results.replaceChildren(...data.items.map(item => listingCard(item, wishState)));
            else {
                const filtered = fields.some(key => query.has(key));
                showState(results, filtered ? "No matching equipment" : "No active listings yet",
                    filtered ? "Try a broader search or clear your filters." : "Verified owners and clubs can publish equipment here.",
                    filtered ? link("Clear filters", "/marketplace.html", "secondary") : link("List your equipment", "/my-equipment.html", "secondary"));
            }
            $("#pages").hidden = data.totalPages <= 1;
            $("#page-number").textContent = "Page " + (data.page + 1) + " of " + data.totalPages;
            $("#previous").disabled = data.page === 0;
            $("#next").disabled = data.page + 1 >= data.totalPages;
        } catch (error) {
            if (revision !== sequence) return;
            $("#result-count").textContent = "Equipment listings";
            showState(results, "Couldn’t load equipment", error.message, action("Try again", () => load(query)));
        } finally {
            if (revision === sequence) results.setAttribute("aria-busy", "false");
        }
    }

    function update(query, replace = false) {
        const search = query.toString();
        const url = location.pathname + (search ? "?" + search : "");
        if (replace) history.replaceState(null, "", url);
        else if (url !== location.pathname + location.search) history.pushState(null, "", url);
        load(query);
    }
    function changePage(page, replace) {
        const query = new URLSearchParams(applied);
        if (page > 0) query.set("page", String(page));
        else query.delete("page");
        update(query, replace);
    }
    function restore() {
        const query = new URLSearchParams(location.search);
        for (const key of fields) form.elements[key].value = query.get(key) || "";
        sort.value = query.get("sort") || "newest";
        form.elements.maxPrice.setCustomValidity("");
        load(query);
    }
    form.addEventListener("input", () => form.elements.maxPrice.setCustomValidity(""));
    form.addEventListener("submit", event => {
        event.preventDefault();
        const query = new URLSearchParams();
        for (const key of fields) {
            const value = form.elements[key].value.trim();
            if (value) query.set(key, value);
        }
        if (query.has("minPrice") && query.has("maxPrice") && Number(query.get("minPrice")) > Number(query.get("maxPrice"))) {
            form.elements.maxPrice.setCustomValidity("Maximum must be at least the minimum daily rate.");
            form.reportValidity();
            return;
        }
        if (sort.value !== "newest") query.set("sort", sort.value);
        update(query);
    });
    sort.addEventListener("change", () => {
        const query = new URLSearchParams(applied);
        query.delete("page");
        if (sort.value === "newest") query.delete("sort");
        else query.set("sort", sort.value);
        update(query);
    });
    $("#previous").addEventListener("click", () => changePage(activePage - 1));
    $("#next").addEventListener("click", () => changePage(activePage + 1));
    window.addEventListener("popstate", restore);
    restore();
    await loadCategories();
}

async function wireSave(id) {
    const button = $("#save-item");
    const message = $("#saving-message");
    let saved;
    try {
        const session = await api("/api/v1/auth/session");
        if (!session?.authenticated) {
            button.hidden = true;
            $("#auth-link").textContent = "Sign in to save equipment";
            $("#auth-link").hidden = false;
            return;
        }
        const items = await api(WISHLIST);
        saved = items.some(item => item.id === id);
    } catch (error) {
        if (error.status === 401) {
            button.hidden = true;
            $("#auth-link").textContent = "Sign in to save equipment";
            $("#auth-link").hidden = false;
        } else {
            message.replaceChildren(document.createTextNode("Couldn’t load wishlist status. "), action("Retry", () => wireSave(id)));
        }
        return;
    }
    const sync = () => {
        button.textContent = saved ? "Remove from wishlist" : "Save to wishlist";
        button.setAttribute("aria-pressed", String(saved));
        button.disabled = false;
    };
    message.textContent = "";
    sync();
    button.onclick = async () => {
        button.disabled = true;
        message.textContent = "";
        try {
            await api(WISHLIST + "/" + id, saved ? "DELETE" : "PUT");
            saved = !saved;
            message.textContent = saved ? "Saved to your wishlist." : "Removed from your wishlist.";
        } catch (error) {
            message.textContent = error.message;
            if (error.status === 401) $("#auth-link").hidden = false;
        } finally {
            sync();
        }
    };
}

async function related(item) {
    const section = $("#related-section");
    const container = $("#related");
    const params = new URLSearchParams({categoryId: String(item.categoryId), size: "4"});
    $("#category-browse").href = "/marketplace.html?categoryId=" + encodeURIComponent(item.categoryId);
    section.hidden = false;
    skeletons(container);
    try {
        const data = await api(EQUIPMENT + "?" + params);
        const others = data.items.filter(other => other.id !== item.id).slice(0, 3);
        if (others.length) container.replaceChildren(...others.map(listingCard));
        else showState(container, "No other listings in this category yet.");
    } catch (error) {
        showState(container, "Couldn’t load related equipment", error.message, action("Retry", () => related(item)));
    } finally {
        container.setAttribute("aria-busy", "false");
    }
}

async function details() {
    const id = new URLSearchParams(location.search).get("id");
    const wait = $("#detail-loading");
    if (!id || !/^\d+$/.test(id)) {
        showState(wait, "Select a listing", "Choose equipment to see its details.", link("Browse equipment", "/marketplace.html", "secondary"));
        return;
    }
    try {
        const item = await api(EQUIPMENT + "/" + id);
        $("#equipment-name").textContent = item.name;
        document.title = item.name + " · ProtoPool";
        $("#category-label").textContent = item.categoryName;
        $("#model-line").textContent = [item.brand, item.model, item.sample ? "Development sample" : ""].filter(Boolean).join(" · ");
        renderPhoto($("#detail-photo"), item);
        $("#price").replaceChildren(document.createTextNode(priceFormat.format(item.dailyRate)), make("small", " / day"));
        const facts = [["Owner", item.ownerName + (item.verifiedOwner ? " · Verified owner" : " · Unverified")],
            ["Pickup location", item.location], ["Condition", labelFor(item.condition)],
            ["Quantity listed", item.quantity], ["Listing status", labelFor(item.status)]];
        if (item.deposit != null) facts.push(["Refundable deposit", priceFormat.format(item.deposit)]);
        if (item.replacementCost != null) facts.push(["Estimated purchase cost", priceFormat.format(item.replacementCost)]);
        $("#facts").replaceChildren(...facts.map(([key, value]) => fact(key, value)));
        $("#description").textContent = item.description;
        const specs = Object.entries(item.specifications || {});
        if (specs.length) $("#specs").replaceChildren(...specs.map(([key, value]) => fact(key, value)));
        else $("#specs").replaceWith(make("p", "No technical specifications supplied."));
        wait.hidden = true;
        $("#detail").hidden = false;
        await Promise.all([wireSave(item.id), mountBookingPanel(item), related(item)]);
    } catch (error) {
        const missing = error.status === 404;
        showState(wait, missing ? "Listing unavailable" : "Couldn’t load this listing",
            missing ? "The equipment may have been deactivated." : error.message,
            missing ? link("Browse equipment", "/marketplace.html", "secondary") : action("Retry", details));
    }
}

async function wishlist() {
    const container = $("#wishlist-items");
    const message = $("#wishlist-message");
    skeletons(container);
    try {
        const items = await api(WISHLIST);
        let count = items.length;
        const showCount = () => {
            $("#wishlist-count").textContent = count === 1 ? "1 saved listing" : count + " saved listings";
            if (!count) showState(container, "Your wishlist is empty", "Save equipment from its listing page.",
                link("Browse equipment", "/marketplace.html", "secondary"));
        };
        container.replaceChildren(...items.map(item => {
            const card = listingCard(item);
            const remove = action("Remove", async () => {
                remove.disabled = true;
                try {
                    await api(WISHLIST + "/" + item.id, "DELETE");
                    card.remove();
                    count--;
                    showCount();
                    message.textContent = item.name + " removed from wishlist.";
                } catch (error) {
                    message.textContent = error.message;
                    if (error.status === 401) message.append(" ", link("Sign in", "/login.html"));
                    remove.disabled = false;
                }
            }, "secondary wishlist-remove");
            card.append(remove);
            return card;
        }));
        showCount();
    } catch (error) {
        if (error.status === 401) {
            location.replace("/login.html?session=expired&next=" + encodeURIComponent(location.pathname + location.search));
            return;
        }
        showState(container, "Couldn’t load your wishlist", error.message, action("Retry", wishlist));
    } finally {
        container.setAttribute("aria-busy", "false");
    }
}

const initializers = {marketplace: browse, equipment: details, wishlist};
initializers[document.body.dataset.catalog]();
initStudentNotificationBell();
window.addEventListener("pageshow", event => {
    if (event.persisted) location.reload();
});
