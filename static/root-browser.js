// 首次设置与源数据共用目录选择器。选择只交给调用方，首次设置在最后一步统一保存。
window.createRootBrowser = (hasPath, onChoose) => {
    const browser = document.getElementById("root-browser");
    const $ = selector => browser.querySelector(selector);
    const icon = (name, classes = "") => window.appIcon(name, classes);
    const el = (tag, classes = "", text = "") => {
        const node = document.createElement(tag);
        node.className = classes;
        node.textContent = text;
        return node;
    };
    const button = (text, action, classes) => {
        const node = el("button", classes, text);
        node.type = "button";
        node.addEventListener("click", action);
        return node;
    };
    const automatic = $("[data-root-automatic]");
    const choose = $("[data-root-choose]");
    let request = 0;

    async function browse(path) {
        const crumbs = $("[data-root-crumbs]"), folders = $("[data-root-folders]");
        const id = ++request;
        choose.disabled = true;
        $("[data-root-target]").textContent = "";
        const loading = el("li", "root-folders-status");
        loading.append(el("span", "spinner-border spinner-border-sm"), el("span", "ms-2", "读取中…"));
        folders.replaceChildren(loading);
        let data;
        try {
            const response = await fetch(`${browser.dataset.browseUrl}?${new URLSearchParams({ path })}`, {cache: "no-store"});
            data = await response.json();
            if (id !== request) return;
            if (!response.ok) throw new Error(data.error || "无法读取目录");
        } catch (error) {
            if (id !== request) return;
            const retry = button("重试", () => browse(path), "btn btn-sm chip-btn ms-2");
            const message = el("li", "root-folders-status", error.message);
            message.append(retry);
            folders.replaceChildren(message);
            return;
        }
        browser.dataset.path = data.path;
        crumbs.replaceChildren();
        const parts = data.path.split("/").filter(Boolean);
        const crumb = (label, target, current) => {
            const item = el("li", "d-flex align-items-center gap-1");
            if (target !== "/") item.append(icon("chevron-right", "root-crumb-sep"));
            const node = button(label, () => browse(target), "btn btn-link root-crumb p-0");
            if (target === "/") { node.textContent = ""; node.append(icon("network")); node.setAttribute("aria-label", "根目录"); }
            if (current) node.setAttribute("aria-current", "location");
            item.append(node); crumbs.append(item);
        };
        crumb("/", "/", !parts.length);
        parts.forEach((part, index) => crumb(part, `/${parts.slice(0, index + 1).join("/")}`, index === parts.length - 1));
        folders.replaceChildren();
        for (const folder of data.folders) {
            const item = el("li");
            const node = button("", () => browse(folder.path), "root-folder btn text-start");
            node.append(icon("folder"), el("span", "text-truncate flex-grow-1", folder.name), icon("chevron-right", "text-body-secondary"));
            item.append(node); folders.append(item);
        }
        if (!data.folders.length) folders.append(el("li", "root-folders-status", "没有子目录"));
        const added = hasPath(data.path);
        automatic.disabled = added || data.path === "/";
        choose.disabled = data.path === "/" || added;
        choose.textContent = added ? "已添加" : "添加此目录";
        $("[data-root-target]").textContent = data.path === "/" ? "进入一个目录后添加" : added ? "这个目录已在扫描列表中" : `将扫描 ${parts[parts.length - 1]} 及其子目录`;
    }
    choose.addEventListener("click", async () => {
        if (choose.disabled) return;
        choose.disabled = true;
        const id = request;
        const saved = await onChoose(browser.dataset.path, automatic.checked);
        if (request !== id) return;
        if (saved !== false) bootstrap.Modal.getInstance(browser)?.hide();
        else choose.disabled = false;
    });
    return path => {
        automatic.checked = true;
        $("[data-root-crumbs]").replaceChildren();
        bootstrap.Modal.getOrCreateInstance(browser).show();
        browse(path);
    };
};
