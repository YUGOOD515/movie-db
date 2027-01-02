// Site-wide behavior: image fallbacks, theme, filter forms and notifications.
window.appIcon = (name, classes = '') => {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', `app-icon ${classes}`.trim()); svg.setAttribute('width','16'); svg.setAttribute('height','16'); svg.setAttribute('aria-hidden','true'); svg.setAttribute('focusable','false'); svg.dataset.icon = name;
    const use = document.createElementNS(svg.namespaceURI, 'use');
    use.setAttribute('href', `${document.body.dataset.iconUrl}#${name}`); svg.append(use); return svg;
};
// Page scripts (detail.js, manager.js, …) reuse the helpers exposed on window.
(() => {
    function bindMediaFallback(root = document) {
        root.querySelectorAll("[data-media-image]:not([data-fallback-bound])").forEach((image) => {
            image.setAttribute("data-fallback-bound", "");
            const failed = () => {
                image.classList.add("d-none");
                const fallback = image.parentElement?.querySelector(".image-fallback")
                    || image.closest(".detail-hero")?.querySelector(".detail-backdrop-fallback");
                fallback?.classList.remove("d-none");
                fallback?.classList.add("d-flex");
            };
            image.addEventListener("error", failed);
            if (image.hasAttribute("src") && image.complete && !image.naturalWidth) failed();
        });
        root.querySelectorAll("[data-media-logo]:not([data-fallback-bound])").forEach((logo) => {
            logo.setAttribute("data-fallback-bound", "");
            const failed = () => {
                logo.classList.add("d-none");
                logo.parentElement?.querySelector("[data-logo-fallback]")?.classList.remove("visually-hidden");
            };
            logo.addEventListener("error", failed);
            if (logo.hasAttribute("src") && logo.complete && !logo.naturalWidth) failed();
        });
    }

    bindMediaFallback();
    window.bindMediaFallback = bindMediaFallback;

    // 下拉选择：原生 <select> 的弹出列表由系统绘制，和站内菜单不一致。带 data-ui-select 的换成
    // Bootstrap 下拉（.media-menu），原生 select 隐藏后继续保存取值、触发 change；
    // 脚本直接改了 value 或选项后调用 syncSelect 刷新显示。
    // data-ui-select="filter" 是工具栏里的筛选胶囊：选中条件后变为强调色，并在右侧给出清除按钮；选项多时菜单分两列。
    function syncSelect(select) {
        const toggle = select.uiToggle;
        if (!toggle) return;
        toggle.querySelector("span").textContent = select.selectedOptions[0]?.textContent || "";
        toggle.disabled = select.disabled;
        toggle.classList.toggle("is-invalid", select.classList.contains("is-invalid"));
        if (select.dataset.uiSelect === "filter") toggle.parentElement.classList.toggle("is-filtered", Boolean(select.value));
    }

    function enhanceSelect(select) {
        if (select.uiToggle) { syncSelect(select); return; }
        const wrap = document.createElement("div");
        const filter = select.dataset.uiSelect === "filter";
        wrap.className = `dropdown ui-select${filter ? " ui-filter" : ""}`;
        const toggle = document.createElement("button");
        toggle.type = "button";
        toggle.className = "form-select ui-select-toggle";
        toggle.id = `${select.id || select.name}-toggle`;
        toggle.dataset.bsToggle = "dropdown";
        toggle.setAttribute("aria-expanded", "false");
        toggle.append(document.createElement("span"));
        if (filter && select.getAttribute("aria-label")) toggle.setAttribute("aria-describedby", `${toggle.id}-label`);
        const menu = document.createElement("ul");
        menu.className = `dropdown-menu media-menu ui-select-menu${filter && select.options.length > 9 ? " is-columns" : ""}`;
        // 每次打开时按当前选项重建，选项由脚本动态填充时也不会过期
        toggle.addEventListener("show.bs.dropdown", () => {
            menu.replaceChildren(...[...select.options].map((option) => {
                const item = document.createElement("li");
                const choice = document.createElement("button");
                choice.type = "button";
                choice.className = `dropdown-item${option.selected ? " active" : ""}`;
                choice.textContent = option.textContent;
                choice.disabled = option.disabled;
                if (option.selected) choice.setAttribute("aria-current", "true");
                choice.addEventListener("click", () => {
                    if (select.value !== option.value) {
                        select.value = option.value;
                        select.dispatchEvent(new Event("change", { bubbles: true }));
                    }
                    syncSelect(select);
                    toggle.focus();
                });
                item.append(choice);
                return item;
            }));
        });
        toggle.addEventListener("shown.bs.dropdown", () => menu.querySelector(".active")?.focus());
        select.addEventListener("change", () => syncSelect(select));
        new MutationObserver(() => syncSelect(select)).observe(select, { attributes: true, attributeFilter: ["class", "disabled"] });
        document.querySelectorAll(`label[for="${select.id}"]`).forEach((label) => { label.htmlFor = toggle.id; });
        select.hidden = true;
        select.tabIndex = -1;
        wrap.append(toggle, menu);
        if (filter) {
            const label = document.createElement("span");
            label.id = `${toggle.id}-label`;
            label.hidden = true;
            label.textContent = select.getAttribute("aria-label");
            const clear = document.createElement("button");
            clear.type = "button";
            clear.className = "ui-filter-clear";
            clear.setAttribute("aria-label", `清除${label.textContent}筛选`);
            clear.append(window.appIcon("x"));
            clear.addEventListener("click", () => {
                select.value = "";
                select.dispatchEvent(new Event("change", { bubbles: true }));
                toggle.focus();
            });
            wrap.append(clear, label);
        }
        select.after(wrap);
        select.uiToggle = toggle;
        syncSelect(select);
    }

    document.querySelectorAll("select[data-ui-select]").forEach(enhanceSelect);
    window.syncSelect = syncSelect;
    window.enhanceSelect = enhanceSelect;

    // Theme toggle
    const themeToggle = document.getElementById("theme-toggle");
    if (themeToggle) {
        function syncThemeControl() {
            const isDark = document.documentElement.dataset.bsTheme === "dark";
            const label = isDark ? "切换为浅色主题" : "切换为深色主题";
            themeToggle.replaceChildren(window.appIcon(isDark ? 'sun' : 'moon'));
            themeToggle.setAttribute("aria-label", label);
            themeToggle.setAttribute("title", label);
        }

        themeToggle.addEventListener("click", () => {
            const nextTheme = document.documentElement.dataset.bsTheme === "dark"
                ? "light"
                : "dark";
            document.documentElement.dataset.themeSwitching = "";
            document.documentElement.dataset.bsTheme = nextTheme;
            void document.documentElement.offsetHeight;
            requestAnimationFrame(() => {
                delete document.documentElement.dataset.themeSwitching;
            });
            try {
                localStorage.setItem("media-theme", nextTheme);
            } catch {
                // Private windows may block storage; the theme still applies to this page.
            }
            syncThemeControl();
        });

        syncThemeControl();
    }

    // Filter forms are server-owned: choices submit immediately. Dropdown
    // options write `[data-filter-set]` into the same-named hidden field.
    document.querySelectorAll("form[data-auto-submit]").forEach((form) => {
        form.addEventListener("change", (event) => {
            if (event.target.matches("input[type='radio'], input[type='checkbox'], select")) {
                form.requestSubmit();
            }
        });
        form.addEventListener("click", (event) => {
            const option = event.target.closest("[data-filter-set]");
            const field = option && form.elements.namedItem(option.dataset.filterSet);
            if (!field) {
                return;
            }
            field.value = option.dataset.filterValue;
            if (option.dataset.filterSet === "year" && form.elements.namedItem("decade")) {
                form.elements.namedItem("decade").value = "";
            } else if (option.dataset.filterSet === "decade" && form.elements.namedItem("year")) {
                form.elements.namedItem("year").value = "";
            }
            form.requestSubmit();
        });
    });

    // Global top-right notifications. Flask flash messages and client-side
    // actions share the same queue so notifications never overlap.
    const appToastQueue = [];
    let appToastActive = false;
    let appToastTimer = 0;
    let appToastNextTimer = 0;

    function finishAppToast() {
        clearTimeout(appToastTimer);
        clearTimeout(appToastNextTimer);
        appToastTimer = 0;
        const toast = document.querySelector(".save-toast");
        toast?.classList.remove("save-toast--show");
        const delay = window.matchMedia("(prefers-reduced-motion: reduce)").matches ? 0 : 150;
        appToastNextTimer = window.setTimeout(() => {
            appToastNextTimer = 0;
            appToastActive = false;
            showNextAppToast();
        }, delay);
    }

    function renderAppToast(notification) {
        let toast = document.querySelector(".save-toast");
        if (!toast) {
            toast = document.createElement("div");
            toast.className = "save-toast";
            document.body.appendChild(toast);
        }
        if (!notification) {
            toast.classList.remove("save-toast--show");
            return;
        }
        const isError = ["danger", "error"].includes(notification.category);
        const icon = window.appIcon(isError ? 'circle-alert' : notification.category === 'warning' ? 'triangle-alert' : notification.category === 'success' ? 'circle-check' : 'info');
        const message = document.createElement("span");
        message.textContent = notification.message;
        toast.replaceChildren(icon, message);
        // 可选的操作按钮，例如“查看进度”打开任务详情
        if (notification.action) {
            const button = document.createElement("button");
            button.type = "button";
            button.className = "btn btn-sm chip-btn save-toast-action";
            button.textContent = notification.action.label;
            button.addEventListener("click", () => {
                finishAppToast();
                notification.action.run();
            }, { once: true });
            toast.append(button);
        }
        toast.setAttribute("role", isError ? "alert" : "status");
        toast.setAttribute("aria-live", isError ? "assertive" : "polite");
        toast.classList.toggle("save-toast--error", isError);
        toast.classList.toggle("save-toast--warning", notification.category === "warning");
        toast.classList.toggle("save-toast--success", notification.category === "success");
        toast.classList.add("save-toast--show");
    }

    function showAppToast(message, category = "success", action = null) {
        if (!message) {
            return;
        }
        if (!appToastQueue.some(item => item.message === message && item.category === category)) appToastQueue.push({ message, category, action });
        if (!appToastActive) {
            showNextAppToast();
        }
    }

    function showNextAppToast() {
        clearTimeout(appToastTimer);
        clearTimeout(appToastNextTimer);
        const notification = appToastQueue.shift();
        if (!notification) {
            appToastActive = false;
            renderAppToast(null);
            return;
        }
        appToastActive = true;
        renderAppToast(notification);
        const toast = document.querySelector(".save-toast");
        toast.classList.remove("save-toast--show");
        void toast.offsetWidth;
        toast.classList.add("save-toast--show");
        const isUrgent = ["danger", "error", "warning"].includes(notification.category);
        appToastTimer = window.setTimeout(finishAppToast, isUrgent || notification.action ? 5000 : 2200);
    }

    window.showAppToast = showAppToast;
    document.querySelectorAll("[data-flash-toast]").forEach((message) => {
        showAppToast(message.textContent.trim(), message.dataset.category);
    });
})();

// Read-only snapshot (cloud copy while the local app is offline): write
// controls stay visible but are disabled, and any submission explains why.
(() => {
    if (!document.body.hasAttribute("data-read-only")) {
        return;
    }
    const message = "本地 MovieDB 未连接，当前为只读快照。";
    const writeControls = [
        "form[method='post' i] button",
        "form[method='post' i] input",
        "[data-start-url]",
        "[data-title-delete-open]",
    ].join(",");

    document.querySelectorAll(writeControls).forEach((control) => {
        if (control.type === "hidden") {
            return;
        }
        control.disabled = true;
        control.classList.add("read-only-disabled");
        control.setAttribute("title", message);
    });
    document.addEventListener("submit", (event) => {
        if ((event.target.method || "").toLowerCase() !== "post") {
            return;
        }
        event.preventDefault();
        event.stopImmediatePropagation();
        window.showAppToast?.(message, "warning");
    }, true);
})();

// MovieDB desktop window (pywebview): keep the native title bar in step with
// the page theme and open other sites in the system browser.
(() => {
    // WKWebView (macOS window) never asks about "beforeunload", so pages with
    // unsaved changes would be left silently. Ask the same listeners ourselves:
    // the native menu (back / reload / settings…) and in-app links call this first.
    const canLeave = () => {
        const probe = new Event("beforeunload", { cancelable: true });
        window.dispatchEvent(probe);
        return !probe.defaultPrevented;
    };
    window.moviedbConfirmLeave = () => canLeave() || window.confirm("有未保存的修改，离开后会丢失。确定离开吗？");
    const isMac = /Macintosh|Mac OS X/.test(navigator.userAgent);
    let ready = false;
    const connect = () => {
        const api = window.pywebview?.api;
        if (ready || !api?.set_theme) {
            return;
        }
        ready = true;
        const root = document.documentElement;
        root.classList.add("is-desktop");
        const syncTheme = () => api.set_theme(root.dataset.bsTheme === "light" ? "light" : "dark");
        new MutationObserver(syncTheme).observe(root, { attributes: true, attributeFilter: ["data-bs-theme"] });
        syncTheme();
        document.addEventListener("click", (event) => {
            const link = event.target.closest?.("a[href]");
            if (!link || event.defaultPrevented || event.button !== 0) {
                return;
            }
            const target = new URL(link.href, location.href);
            if (!/^https?:$/.test(target.protocol)) {
                return;
            }
            if (target.origin === location.origin) {
                const samePage = target.pathname === location.pathname && target.search === location.search;
                const special = link.target || link.hasAttribute("download")
                    || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey;
                if (isMac && !samePage && !special && !window.moviedbConfirmLeave()) {
                    event.preventDefault();
                }
                return;
            }
            event.preventDefault();
            api.open_external(target.href);
        });
    };
    connect();
    window.addEventListener("pywebviewready", connect);
})();
