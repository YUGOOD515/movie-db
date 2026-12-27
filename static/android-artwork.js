// One picker for the entire grid. manager.js owns selection, discard and batch saves.
(() => {
    const picker = document.getElementById("artwork-picker");
    const tabs = [...picker.querySelectorAll("[data-artwork-tab]")];
    const body = picker.querySelector(".modal-body");
    const preview = picker.querySelector("[data-artwork-preview]");
    const download = picker.querySelector("[data-original-link]");
    let card, options;

    function showType(type) {
        for (const tab of tabs) {
            const active = tab.dataset.artworkTab === type;
            tab.classList.toggle("active", active);
            tab.setAttribute("aria-pressed", String(active));
        }
        options.dataset.kind = type;
        for (const button of options.children) {
            button.hidden = button.dataset.type !== type;
            if (button.hidden) continue;
            if (!button.querySelector("img")) {
                const image = new Image();
                image.alt = "";
                image.src = button.dataset.src;
                button.append(image, window.appIcon("check"));
            }
        }
        const current = options.querySelector(".active:not([hidden])") || options.querySelector("button:not([hidden])");
        download.href = current.dataset.original;
        body.scrollTop = 0;
    }

    picker.addEventListener("show.bs.modal", ({ relatedTarget }) => {
        card = relatedTarget.closest(".overview-card");
        picker.querySelector("#artwork-heading").textContent = card.dataset.name;
        picker.querySelector("[data-artwork-meta]").textContent = card.querySelector(".overview-card-ids").textContent;
        const row = card.querySelector(".overview-artwork-row").cloneNode(true);
        row.querySelectorAll("button").forEach(button => button.remove());
        preview.replaceChildren(row);
        options = card.querySelector("[data-artwork-options]");
        body.append(options);
        options.hidden = false;
        for (const tab of tabs) {
            tab.disabled = !options.querySelector(`[data-type="${tab.dataset.artworkTab}"]`);
        }
        const requested = tabs.find(tab => !tab.disabled && tab.dataset.artworkTab === relatedTarget.dataset.openType);
        showType((requested || tabs.find(tab => !tab.disabled)).dataset.artworkTab);
    });

    tabs.forEach(tab => tab.addEventListener("click", () => showType(tab.dataset.artworkTab)));
    body.addEventListener("click", event => {
        const button = event.target.closest("[data-artwork-option]");
        if (!button) return;
        const image = preview.querySelector(`[data-preview-type="${button.dataset.type}"]`);
        image.src = button.dataset.src;
        image.classList.remove("d-none");
        image.parentElement.querySelector(".image-fallback")?.classList.add("d-none");
        download.href = button.dataset.original;
    });
    picker.addEventListener("hidden.bs.modal", () => {
        options.hidden = true;
        card.querySelector("form").append(options);
        preview.replaceChildren();
    });
})();
