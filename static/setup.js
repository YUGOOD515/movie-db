// 首次使用引导：账号 → 网盘 → 影视目录。仅在检测失败时补充影视资料设置。
// 片源一步：上方横排选网盘，能扫码的默认扫码（点选即出二维码），其他登录方式和高级项用按钮原位切换。
(() => {
    const root = document.querySelector("[data-onboard]");
    if (!root) return;
    const form = root.querySelector("[data-onboard-form]");
    const scenes = Object.fromEntries([...root.querySelectorAll("[data-scene]")].map(node => [node.dataset.scene, node]));
    const tiles = [...root.querySelectorAll(".onboard-tile")];
    const progress = root.querySelector("[data-progress]");
    const metadataFields = ["TMDB_TOKEN", "TMDB_PROXY", "image_proxy"];
    const cloudBadge = root.querySelector("[data-onboard-cloud-badge]");
    const cloudLoginButton = root.querySelector("[data-onboard-cloud-login]");
    const nextButton = scenes.welcome.querySelector("[data-go]");
    const pairOpen = root.querySelector("[data-onboard-pair-open]");
    const pairDialog = root.querySelector("[data-onboard-pair]");
    const pairCode = pairDialog.querySelector("[data-pair-code]");
    const pairSubmit = pairDialog.querySelector("[data-pair-submit]");
    const pairMessage = pairDialog.querySelector("[data-pair-message]");
    let cloudPollTimer = null, cloudInfo = null;

    function stopCloudPoll() {
        clearInterval(cloudPollTimer);
        cloudPollTimer = null;
    }

    function showAccount(info) {
        if (!info?.signed_in && info?.enabled !== false) return;
        stopCloudPoll();
        if (pairDialog.open) pairDialog.close();
        cloudInfo = info;
        cloudLoginButton.hidden = pairOpen.hidden = true;
        nextButton.classList.replace("onboard-link", "media-primary-action");
        nextButton.textContent = "继续连接网盘";
        scenes.welcome.querySelector("h1").textContent = info.signed_in ? "登录成功" : "欢迎使用 MovieDB";
        scenes.welcome.querySelector(".onboard-lead").textContent = "连接网盘并选择影片目录，MovieDB 会自动整理你的电影和剧集。";
        cloudBadge.hidden = false;
        cloudBadge.textContent = info.signed_in ? `已登录 · ${info.account?.display_name || "MovieDB"} · ${info.account?.active_plus ? "MovieDB Plus" : "免费版"}` : "云服务已停用，使用本机配置继续。";
    }

    function checkMetadata() {
        const request = post("/setup/test/tmdb", payload({ with_posters: !postersShown }));
        tmdbCheck = request;
        request.then(result => {
            if (request !== tmdbCheck) return;
            metadata = result;
            tmdbResult(result);
        });
    }

    function signedIn(info) {
        if (!info?.signed_in || cloudInfo?.signed_in) return;
        showAccount(info);
        checkMetadata();
        nextButton.focus({ preventScroll: true });
    }

    function startCloudPoll() {
        stopCloudPoll();
        const deadline = Date.now() + 600000;
        let checking = false;
        const timer = setInterval(async () => {
            if (Date.now() >= deadline) {
                stopCloudPoll();
                cloudBadge.textContent = "登录等待已超时，请重新登录或使用配对码。";
                return;
            }
            if (checking) return;
            checking = true;
            try {
                const response = await fetch("/cloud/status", { headers: { Accept: "application/json" } });
                const info = await response.json();
                if (timer === cloudPollTimer) signedIn(info);
            } catch {} finally { checking = false; }
        }, 1500);
        cloudPollTimer = timer;
    }

    cloudLoginButton.addEventListener("click", async () => {
        stopCloudPoll();
        cloudLoginButton.disabled = true;
        cloudLoginButton.setAttribute("aria-busy", "true");
        const res = await post("/cloud/login/start", {});
        cloudLoginButton.disabled = false;
        cloudLoginButton.removeAttribute("aria-busy");
        if (at !== "welcome" || cloudLoginButton.hidden) return;
        cloudBadge.hidden = false;
        if (!res.ok || !res.login_url) {
            cloudBadge.textContent = res.message || "无法打开登录页，请使用配对码登录。";
            return;
        }
        const link = document.createElement("a");
        link.href = res.login_url;
        link.target = "_blank";
        link.rel = "noopener";
        link.textContent = "重新打开登录页";
        cloudBadge.replaceChildren("在浏览器中登录并点击「返回 MovieDB」。", link);
        startCloudPoll();
        try {
            if (await window.pywebview?.api?.open_external?.(res.login_url)) return;
        } catch {}
        window.open(res.login_url, "_blank", "noopener");
    });

    pairOpen.addEventListener("click", () => {
        pairMessage.textContent = "";
        pairDialog.showModal();
    });
    pairDialog.querySelector("[data-pair-close]").addEventListener("click", () => pairDialog.close());
    pairDialog.addEventListener("close", () => { pairCode.value = ""; });
    pairSubmit.addEventListener("click", async () => {
        const code = pairCode.value.replace(/[-\s]/g, "").toUpperCase();
        if (!/^[A-Z0-9]{8}$/.test(code)) {
            pairMessage.textContent = "请输入完整的 8 位配对码。";
            return;
        }
        pairSubmit.disabled = true;
        pairSubmit.setAttribute("aria-busy", "true");
        const result = await post("/cloud/pair", { code });
        pairSubmit.disabled = false;
        pairSubmit.removeAttribute("aria-busy");
        if (result.ok) signedIn(result.cloud);
        else pairMessage.textContent = result.message || "配对失败，请重新获取配对码。";
    });
    const useExistingButton = root.querySelector("[data-drive-use-existing]");
    const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
    const field = name => form.elements.namedItem(name);
    let metadata = null;
    let state = null, at = "welcome", busy = false, postersShown = false, tmdbCheck = Promise.resolve(null);

    const el = (tag, className, text) => {
        const node = document.createElement(tag);
        if (className) node.className = className;
        if (text != null) node.textContent = text;
        return node;
    };
    const icon = name => window.appIcon(name);

    function payload(extra = {}) {
        const data = Object.fromEntries(metadataFields.map(name => {
            const input = field(name);
            return [name, input.type === "checkbox" ? input.checked : input.value.trim()];
        }));
        return { ...data, ...extra };
    }

    async function post(url, body) {
        try {
            const response = await fetch(url, {
                method: "POST", headers: { "Content-Type": "application/json", Accept: "application/json" },
                body: JSON.stringify(body),
            });
            try { return await response.json(); } catch { return { ok: false, message: `请求失败（HTTP ${response.status}）` }; }
        } catch {
            return { ok: false, message: "MovieDB 没有响应，请确认程序仍在运行。" };
        }
    }

    // 忙碌时锁住所有操作；触发的按钮原位显示转圈（宽度不变）
    function setBusy(value, button) {
        busy = value;
        root.querySelectorAll("[data-connect], [data-go], [data-drive-use-existing], [data-scene=folders] button, [data-scene=folders] input").forEach(node => { node.disabled = value; });
        if (button) button.toggleAttribute("aria-busy", value);
    }

    function syncProgress() {
        const step = at === "tmdb" ? "drive" : at;
        progress.hidden = false;
        let done = true;
        progress.querySelectorAll("li").forEach(item => {
            const current = step === item.dataset.progressStep;
            if (current) done = false;
            item.classList.toggle("is-current", current);
            item.classList.toggle("is-done", done);
            if (current) item.setAttribute("aria-current", "step"); else item.removeAttribute("aria-current");
        });
    }

    function go(name) {
        if (!scenes[name] || name === at) return;
        root.querySelectorAll("dialog[open]").forEach(node => node.close());  // 换步骤时弹窗一并关掉
        if (at === "welcome") stopCloudPoll();
        scenes[at].hidden = true;
        at = name;
        root.dataset.at = name;
        const scene = scenes[name];
        scene.hidden = false;
        scene.classList.remove("is-entering");
        void scene.offsetWidth;  // 重新触发进场动画
        scene.classList.add("is-entering");
        syncProgress();
        if (name === "drive") { syncDriveView(); syncNav(); }  // 隐藏时量不到横排宽度，显示后再算翻页按钮
        const first = scene.querySelector("input:not([type=checkbox]):not([type=hidden])") || scene.querySelector(".media-primary-action:not([hidden])");
        if (first && window.matchMedia("(pointer: fine)").matches) first.focus({ preventScroll: true });
        window.scrollTo({ top: 0, behavior: reduceMotion.matches ? "auto" : "smooth" });
    }

    // ------------------------------------------------------------ 结果显示

    // 密钥弹窗打开时优先在弹窗中显示检测结果。
    function showResult(service, result) {
        const selector = `[data-result="${service}"]`;
        const box = root.querySelector(`dialog[open] ${selector}`) || scenes[at].querySelector(selector) || root.querySelector(selector);
        if (!box) return;
        box.replaceChildren();
        box.className = "onboard-result";
        if (!result) return;
        const warn = result.ok && result.warnings && result.warnings.length;
        box.classList.add(result.ok ? (warn ? "is-warn" : "is-ok") : "is-fail");
        const head = el("p", "onboard-result-head");
        head.append(icon(result.ok ? (warn ? "circle-alert" : "circle-check") : "circle-x"),
            el("strong", null, result.message || (result.ok ? "已连接" : "失败")));
        if (result.ok && result.details && result.details.length) head.append(el("span", "onboard-result-details", result.details.join(" · ")));
        box.append(head);
        for (const text of (result.ok ? result.warnings || [] : [])) box.append(el("p", "onboard-result-note", text));
    }

    async function testMetadata() {
        if (busy) return null;
        const button = (tmdbDialog.open ? tmdbDialog : scenes.tmdb).querySelector("[data-connect]");
        setBusy(true, button);
        showResult("tmdb", null);
        const result = await post("/setup/test/tmdb", payload({ with_posters: !postersShown }));
        setBusy(false, button);
        metadata = result;
        showResult("tmdb", result);
        return result;
    }

    async function afterDrive() {
        if (at !== "drive" || busy) return;
        const notice = root.querySelector("[data-probing]");
        notice.hidden = false;
        setBusy(true);
        await tmdbCheck;
        setBusy(false);
        notice.hidden = true;
        if (metadata?.ok) go("folders");
        else {
            prepareTmdb();
            go("tmdb");
        }
    }

    async function connect(service) {
        if (service === "drive") {
            root.querySelector("[data-drive-save]").click();
            return;
        }
        if (metadata?.ok) { go("folders"); return; }
        const result = await testMetadata();
        if (!result) return;
        tmdbResult(result);
        if (!result.ok && result.need_token && !tmdbDialog.open) tokenInline();
        if (result.ok) go("folders");
    }

    // 自己的 TMDB 密钥：平时在居中弹窗里；内置密钥不可用、必须填写时把这块直接放进表单
    const tmdbDialog = root.querySelector("[data-tmdb-dialog]");
    const tmdbToken = root.querySelector("[data-tmdb-token]");
    const tokenOpen = root.querySelector("[data-tmdb-token-open]");
    function tokenInline() {
        if (tmdbDialog.open) tmdbDialog.close();
        root.querySelector("[data-tmdb-token-slot]").append(tmdbToken);
        tokenOpen.hidden = true;
    }
    tokenOpen.addEventListener("click", () => {
        tmdbDialog.showModal();
        field("TMDB_TOKEN").focus();
    });
    tmdbDialog.querySelectorAll("[data-tmdb-dialog-close]").forEach(button => button.addEventListener("click", () => tmdbDialog.close()));
    tmdbDialog.addEventListener("click", event => { if (event.target === tmdbDialog) tmdbDialog.close(); });
    tmdbDialog.addEventListener("close", () => showResult("tmdb", metadata || null));

    // 进入 TMDB 步骤前按开场检测的结果预先展开需要填写的部分
    function prepareTmdb() {
        const result = metadata;
        const lead = root.querySelector("[data-tmdb-lead]");
        root.querySelector("[data-login-again]").hidden = Boolean(cloudInfo?.signed_in || cloudInfo?.enabled === false);
        if (result?.need_token || tokenOpen.hidden) {
            tokenInline();
            lead.textContent = "填写自己的 TMDB 密钥，获取影片海报、简介和演员资料。";
        } else {
            lead.textContent = "请检查网络后重试，也可以使用自己的 TMDB 密钥。";
        }
        showResult("tmdb", result?.message ? result : null);
    }

    // ------------------------------------------------------------ 片源：网盘横排与登录方式

    const picker = root.querySelector("[data-drive-picker]");
    const track = picker.querySelector("[data-picker-track]");
    const driveForm = root.querySelector("[data-drive-form]");
    const kindSelect = driveForm.querySelector("[data-drive-kind]");
    const saveButton = driveForm.querySelector("[data-drive-save]");
    const resultBox = driveForm.querySelector("[data-drive-result]");
    const otherButton = driveForm.querySelector("[data-setup-other]");
    const advancedButton = driveForm.querySelector("[data-setup-advanced-open]");
    const importBox = root.querySelector("[data-drive-import-inline]");
    const dialog = driveForm.querySelector("[data-setup-dialog]");
    const dialogBody = dialog.querySelector("[data-setup-dialog-body]");
    const dialogFoot = dialog.querySelector("[data-setup-dialog-foot]");
    const dialogSwitch = dialog.querySelector("[data-setup-dialog-switch]");
    let brand = null, qrKind = "", dialogKind = "";
    // 搬进弹窗的节点原来的位置：关闭时按占位放回
    const homes = new Map();
    const brandKinds = () => brand ? brand.dataset.kinds.split(" ") : [kindSelect.value];
    const fieldsOf = kind => driveForm.querySelector(`[data-drive-fields="${kind}"]`);

    function setKind(kind) {
        if (kindSelect.value === kind) return;
        kindSelect.value = kind;
        kindSelect.dispatchEvent(new Event("change"));  // drives.js 切换字段、停止旧的二维码轮询
        qrKind = "";
    }

    // “其他登录方式”里有哪些：同一家网盘的另一种登录方式（夸克 Cookie、123 开放平台、AList 导入），以及默认方式的手动填写凭据
    function otherOptions() {
        const kinds = brandKinds(), options = [];
        const alt = (brand?.dataset.altLabel || "").replace(/^改(用|为)\s*/, "");
        if (brand?.dataset.brand === "alist") options.push({ kind: "import", label: alt });
        else if (kinds[1]) options.push({ kind: kinds[1], label: alt });
        const first = fieldsOf(kinds[0]);
        if (first.dataset.login !== "form" && first.querySelector("[data-setup-more]")) options.push({ kind: kinds[0], label: "手动填写凭据" });
        return options;
    }

    function selectBrand(item, focus = false) {
        brand = item;
        track.querySelectorAll("[data-brand]").forEach(node => node.setAttribute("aria-checked", String(node === item)));
        track.querySelectorAll("[data-brand]").forEach(node => { node.tabIndex = node === item ? 0 : -1; });
        setKind(brandKinds()[0]);
        item.scrollIntoView({ block: "nearest", inline: "nearest", behavior: reduceMotion.matches ? "auto" : "smooth" });
        if (focus) item.focus();
        syncDriveView();
    }

    // 主页面：只有默认登录方式。扫码 / 授权成功后自动保存，不显示“检测并保存”；表单类网盘的高级项放在“高级设置”弹窗里
    function syncDriveView() {
        if (dialog.open) return;
        const kind = kindSelect.value, fields = fieldsOf(kind), login = fields.dataset.login;
        fields.querySelector("[data-setup-primary]")?.removeAttribute("hidden");
        fields.querySelector("[data-setup-more]")?.setAttribute("hidden", "");
        fields.querySelector("[data-setup-advanced]")?.setAttribute("hidden", "");
        saveButton.hidden = login !== "form";
        otherButton.hidden = !otherOptions().length;
        advancedButton.hidden = !(login === "form" && fields.querySelector("[data-setup-advanced]"));
        // 停在扫码视图时自动获取二维码
        if (login === "qr" && at === "drive" && qrKind !== kind) {
            qrKind = kind;
            fields.querySelector("[data-drive-qr-start]").click();
        }
    }

    // 把节点搬进弹窗，原处留一个同高的占位，背后的页面不跳动
    function borrow(node, target) {
        if (homes.has(node)) { target.append(node); return; }
        const hold = document.createElement("div");
        hold.style.height = `${node.offsetHeight}px`;
        hold.hidden = node.hidden || !node.offsetHeight;
        node.replaceWith(hold);
        homes.set(node, hold);
        target.append(node);
    }
    function giveBack(node) {
        const hold = homes.get(node);
        if (!hold) return;
        hold.replaceWith(node);
        homes.delete(node);
    }

    // 弹窗里显示一种配置：整份字段（不含二维码 / 授权按钮）、高级项、检测结果和“检测并保存”
    function showDialogKind(kind) {
        if (dialogKind && dialogKind !== kind) giveBack(dialogKind === "import" ? importBox : fieldsOf(dialogKind));
        dialogKind = kind;
        dialogSwitch.querySelectorAll("button").forEach(button => button.classList.toggle("active", button.dataset.kind === kind));
        if (kind === "import") {
            importBox.hidden = false;
            borrow(importBox, dialogBody);
            saveButton.hidden = true;
            return;
        }
        setKind(kind);
        const fields = fieldsOf(kind);
        fields.querySelector("[data-setup-primary]")?.setAttribute("hidden", "");
        fields.querySelector("[data-setup-more]")?.removeAttribute("hidden");
        fields.querySelector("[data-setup-advanced]")?.removeAttribute("hidden");
        borrow(fields, dialogBody);
        borrow(resultBox, dialogBody);
        saveButton.hidden = false;
        borrow(saveButton, dialogFoot);
        resultBox.replaceChildren();
        resultBox.className = "onboard-result";
        fields.querySelector("input:not([type=hidden]), textarea, select")?.focus({ preventScroll: true });
    }

    function openDialog(title, options) {
        dialog.querySelector("[data-setup-dialog-title]").textContent = title;
        dialogSwitch.replaceChildren(...options.map(option => {
            const button = el("button", "btn btn-sm", option.label);
            button.type = "button";
            button.dataset.kind = option.kind;
            button.addEventListener("click", () => showDialogKind(option.kind));
            return button;
        }));
        dialogSwitch.hidden = options.length < 2;
        dialog.showModal();
        showDialogKind(options[0].kind);
    }

    // 关闭（取消、Esc、点遮罩、保存成功）：字段、结果和按钮放回原处，回到这家网盘的默认登录方式
    dialog.addEventListener("close", () => {
        if (dialogKind === "import") { giveBack(importBox); importBox.hidden = true; }
        else if (dialogKind) giveBack(fieldsOf(dialogKind));
        giveBack(resultBox);
        giveBack(saveButton);
        dialogKind = "";
        resultBox.replaceChildren();
        resultBox.className = "onboard-result";
        setKind(brandKinds()[0]);
        syncDriveView();
    });
    dialog.querySelectorAll("[data-setup-dialog-close]").forEach(button => button.addEventListener("click", () => dialog.close()));
    dialog.addEventListener("click", event => { if (event.target === dialog) dialog.close(); });
    otherButton.addEventListener("click", () => openDialog("其他登录方式", otherOptions()));
    advancedButton.addEventListener("click", () => openDialog("高级设置", [{ kind: kindSelect.value, label: "" }]));

    track.addEventListener("click", event => {
        const item = event.target.closest("[data-brand]");
        if (item && item !== brand) selectBrand(item);
    });
    // 单选组的方向键：左右移动并选中
    track.addEventListener("keydown", event => {
        if (!["ArrowLeft", "ArrowRight"].includes(event.key)) return;
        const items = [...track.querySelectorAll("[data-brand]")];
        const index = items.indexOf(document.activeElement);
        if (index < 0) return;
        event.preventDefault();
        selectBrand(items[(index + (event.key === "ArrowRight" ? 1 : -1) + items.length) % items.length], true);
    });
    // 哪一侧还有内容：显示那一侧的翻页按钮，并让内容在按钮下渐隐
    function syncNav() {
        const [prev, next] = picker.querySelectorAll("[data-picker-step]");
        prev.disabled = track.scrollLeft <= 1;
        next.disabled = track.scrollLeft + track.clientWidth >= track.scrollWidth - 1;
        picker.dataset.overflow = [prev.disabled ? "" : "start", next.disabled ? "" : "end"].filter(Boolean).join(" ");
    }
    picker.querySelectorAll("[data-picker-step]").forEach(button => button.addEventListener("click", () => {
        track.scrollBy({ left: Number(button.dataset.pickerStep) * track.clientWidth * 0.8, behavior: reduceMotion.matches ? "auto" : "smooth" });
    }));
    track.addEventListener("scroll", syncNav, { passive: true });
    addEventListener("resize", syncNav);
    selectBrand(track.querySelector("[data-brand]"));  // 默认选中横排第一项（夸克）
    syncNav();

    // ------------------------------------------------------------ 海报墙

    function showPosters(names) {
        if (!names.length || postersShown) return;
        postersShown = true;
        tiles.forEach((tile, index) => {
            const img = new Image();
            img.alt = "";
            img.onload = () => {
                tile.style.setProperty("--delay", `${index * 20}ms`);
                tile.classList.add("is-lit");
            };
            tile.append(img);
            img.src = `/setup/poster/w342/${encodeURIComponent(names[index % names.length])}`;
        });
    }

    function tmdbResult(result) {
        root.querySelector("[data-image-warning]").hidden = !result.ok || result.image_ok !== false;
        if (result.ok && result.image_ok !== false) showPosters(result.posters || []);
    }

    // 已经有启用的网盘时，网盘步骤给出“直接使用”的入口（旧数据迁移后常遇到）
    function syncExistingDrive() {
        if (!useExistingButton) return;
        useExistingButton.hidden = !(state && (state.drives || []).some(drive => drive.enabled));
    }

    // 所有选择都暂存在页面里，用户完成设置时一次提交。
    const folders = new Map();
    const pickFolder = root.querySelector("[data-pick-folder]");
    const startLibrary = root.querySelector("[data-start-library]");
    const later = root.querySelector("[data-later]");
    const browseFolders = window.createRootBrowser(path => folders.has(path), (path, automatic) => {
        folders.set(path, automatic);
        renderFolders();
    });
    function renderFolders() {
        const list = root.querySelector("[data-setup-folders]");
        list.replaceChildren();
        for (const [path, enabled] of folders) {
            const row = el("li", "d-flex align-items-center gap-2 py-2 border-bottom");
            const label = el("span", "text-start text-truncate flex-grow-1", path);
            label.title = path;
            const mode = el("label", "form-check form-switch mb-0 small text-nowrap flex-shrink-0", "自动导入");
            const toggle = el("input", "form-check-input me-2");
            toggle.type = "checkbox";
            toggle.checked = enabled;
            toggle.setAttribute("aria-label", `自动导入 ${path}`);
            toggle.onchange = () => folders.set(path, toggle.checked);
            mode.prepend(toggle);
            const remove = el("button", "btn icon-btn");
            remove.type = "button";
            remove.setAttribute("aria-label", `移除 ${path}`);
            remove.append(icon("x"));
            remove.onclick = () => { folders.delete(path); renderFolders(); };
            row.append(icon("folder"), label, mode, remove);
            list.append(row);
        }
        startLibrary.hidden = !folders.size;
        later.hidden = !!folders.size;
        pickFolder.classList.toggle("media-primary-action", !folders.size);
        pickFolder.classList.toggle("onboard-link", !!folders.size);
        pickFolder.querySelector("span").textContent = folders.size ? "继续添加" : "选择目录";
    }
    pickFolder.addEventListener("click", () => browseFolders("/"));
    startLibrary.addEventListener("click", () => finish(startLibrary));
    later.addEventListener("click", () => finish(later));

    // ------------------------------------------------------------ 保存

    async function finish(button) {
        if (busy) return;
        setBusy(true, button);
        showResult("save", null);
        const data = payload();
        data.scan_roots = [...folders.keys()];
        data.auto_import_roots = data.scan_roots.filter(path => folders.get(path));
        const result = await post("/setup/save", data);
        if (!result.ok) {
            setBusy(false, button);
            showResult("save", result);
            return;
        }
        if (data.auto_import_roots.length) {
            try { sessionStorage.setItem("onboard-import", "1"); } catch {}
        }
        location.replace(result.next);
    }

    // ------------------------------------------------------------ 加载

    async function load() {
        state = await (await fetch("/setup/status", { headers: { Accept: "application/json" } })).json();
        if (state.ok === false) throw new Error(state.message);
        for (const [name, value] of Object.entries(state.values)) {
            const input = field(name);
            if (input) input.value = value || "";
        }
        for (const [name, saved] of Object.entries(state.saved)) {
            const input = field(name);
            if (input && saved) input.placeholder = "已保存，留空保持不变";
        }
        syncExistingDrive();
        if (!cloudInfo) showAccount(state.cloud);
        if (state.metadata_source || cloudInfo?.signed_in) checkMetadata();
        else metadata = { ok: false, need_token: true };
    }

    form.addEventListener("input", event => {
        if (!metadataFields.includes(event.target.name)) return;
        metadata = null;
        showResult("tmdb", null);
    });
    form.addEventListener("keydown", event => {
        if (event.key !== "Enter" || !event.target.matches("input:not([type=checkbox])")) return;
        event.preventDefault();
        if (event.target === pairCode) pairSubmit.click();
        else if (at === "drive" || at === "tmdb") connect(at);
    });
    form.addEventListener("submit", event => event.preventDefault());
    root.querySelectorAll("[data-reveal]:not([data-drive-reveal])").forEach(button => button.addEventListener("click", () => {
        const input = button.previousElementSibling, shown = input.type === "text";
        input.type = shown ? "password" : "text";
        button.replaceChildren(icon(shown ? 'eye' : 'eye-off'));
        button.setAttribute("aria-pressed", String(!shown));
        button.setAttribute("aria-label", button.getAttribute("aria-label").replace(/^(显示|隐藏)/, shown ? "显示" : "隐藏"));
        button.title = shown ? "显示" : "隐藏";
    }));
    root.querySelectorAll("[data-go]").forEach(button => button.addEventListener("click", () => {
        if (at === "tmdb" && button.dataset.go === "welcome") {
            field("TMDB_TOKEN").value = "";
            field("image_proxy").checked = false;
            field("TMDB_PROXY").value = state?.values.TMDB_PROXY || "";
            metadata = { ok: false, need_token: true };
            if (state?.metadata_source) checkMetadata();
        }
        go(button.dataset.go);
    }));
    root.querySelectorAll("[data-connect]").forEach(button => button.addEventListener("click", () => connect(button.dataset.connect)));
    useExistingButton?.addEventListener("click", afterDrive);
    document.addEventListener("drive-saved", () => {
        if (dialog.open) dialog.close();  // 在弹窗里检测保存成功：关掉弹窗，直接进入下一步
        if (useExistingButton) useExistingButton.hidden = false;
        afterDrive();
    });

    syncProgress();
    load().catch(() => window.showAppToast?.("无法读取当前状态，请刷新页面。", "danger"));
})();
