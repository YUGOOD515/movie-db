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
    const nextButton = root.querySelector("[data-next]");
    const back = root.querySelector("[data-back]");
    const tmdbButton = root.querySelector("[data-connect]");
    const ratingsKey = form.elements.namedItem("MDBLIST_APIKEY");
    const folders = window.createSetupFolders(root.querySelector("[data-folders]"), syncProgress);
    let includeMetadata = false, ratingsOk = false, nextUrl = "/";
    const pairOpen = root.querySelector("[data-onboard-pair-open]");
    const pairBox = root.querySelector("[data-onboard-pair]");
    const pairCode = pairBox.querySelector("[data-pair-code]");
    const pairSubmit = pairBox.querySelector("[data-pair-submit]");
    const pairMessage = pairBox.querySelector("[data-pair-message]");
    let cloudPollTimer = null, cloudInfo = null;

    function stopCloudPoll() {
        clearInterval(cloudPollTimer);
        cloudPollTimer = null;
    }

    function showAccount(info) {
        if (!info?.signed_in && info?.enabled !== false) return;
        stopCloudPoll();
        pairBox.hidden = true;
        cloudInfo = info;
        cloudLoginButton.hidden = pairOpen.hidden = true;
        syncProgress();
        scenes.welcome.querySelector("h1").textContent = info.signed_in ? "登录成功" : "欢迎使用 MovieDB";
        scenes.welcome.querySelector(".onboard-lead").textContent = "连接网盘并选择影片目录，MovieDB 会自动整理你的电影和剧集。";
        cloudBadge.hidden = false;
        cloudBadge.textContent = "云服务已停用，使用本机配置继续。";
        if (info.signed_in) {
            const avatar = el("span", "account-avatar");
            avatar.append(icon("user-round"));
            const user = el("span");
            user.append(el("strong", "d-block", info.account?.display_name || "MovieDB"),
                info.account?.active_plus ? "MovieDB Plus" : "免费版");
            cloudBadge.replaceChildren(avatar, user);
            if (!reduceMotion.matches) cloudBadge.animate([{ opacity: 0, transform: "translateY(12px)" }, { opacity: 1, transform: "none" }], { duration: 520 });
        }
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
        pairOpen.hidden = true;
        pairBox.hidden = false;
        pairCode.focus();
    });
    pairCode.addEventListener("input", () => {
        const value = pairCode.value.toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 8);
        pairCode.value = value.length > 4 ? value.slice(0, 4) + "-" + value.slice(4) : value;
        if (value.length === 8) pairSubmit.click();
    });
    pairSubmit.addEventListener("click", async () => {
        if (pairSubmit.disabled) return;
        const code = pairCode.value.replace(/[-\s]/g, "").toUpperCase();
        if (!/^[A-Z0-9]{8}$/.test(code)) {
            pairMessage.textContent = "请输入完整的 8 位配对码。";
            return;
        }
        pairSubmit.disabled = true;
        pairMessage.textContent = "正在登录…";
        pairCode.readOnly = true;
        const result = await post("/cloud/pair", { code });
        pairSubmit.disabled = false;
        pairCode.readOnly = false;
        pairSubmit.hidden = result.ok;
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

    function setBusy(value, button) {
        busy = value;
        if (button) {
            if (value) button.setAttribute("aria-busy", "true");
            else button.removeAttribute("aria-busy");
        }
        scenes[at].inert = value;
        syncProgress();
    }

    function syncProgress() {
        progress.querySelector('[data-progress-step="tmdb"]').hidden = !includeMetadata;
        let past = true;
        for (const item of progress.children) {
            const current = item.dataset.progressStep === at;
            if (current) past = false;
            item.classList.toggle("is-current", current);
            item.classList.toggle("is-done", past);
            if (current) item.setAttribute("aria-current", "step");
            else item.removeAttribute("aria-current");
        }
        const count = folders.selected.size;
        const ready = {
            welcome: cloudInfo?.signed_in || cloudInfo?.enabled === false,
            drive: !useExistingButton.hidden,
            tmdb: metadata?.ok && (!ratingsKey.value.trim() || ratingsOk),
            folders: count > 0,
            done: true,
        }[at];
        const label = {
            welcome: ready ? "连接网盘" : "暂不登录",
            drive: ready ? "继续" : "等待连接",
            tmdb: ready ? "继续" : "等待检测",
            folders: count ? `开始整理 ${count} 个目录` : "稍后选择",
            done: "进入片库",
        }[at];
        progress.querySelector(".is-current")?.classList.toggle("full", Boolean(ready));
        back.disabled = busy || at === "welcome" || at === "done";
        nextButton.disabled = busy || (!ready && (at === "drive" || at === "tmdb"));
        nextButton.classList.toggle("media-primary-action", Boolean(ready));
        nextButton.querySelector(".app-icon").toggleAttribute("hidden", !ready);
        const text = nextButton.querySelector("[data-label]");
        if (text.textContent !== label) {
            text.textContent = label;
            if (!reduceMotion.matches) text.animate([{opacity:0, transform:"translateY(8px)"}, {opacity:1, transform:"none"}], {duration:320});
        }
    }

    function go(name) {
        if (busy || name === at) return;
        if (at === "welcome") stopCloudPoll();
        if (at === "drive") driveForm.dispatchEvent(new Event("drive-stop"));
        const order = Object.keys(scenes);
        const direction = order.indexOf(name) > order.indexOf(at) ? 1 : -1;
        const previous = scenes[at];
        previous.inert = true;
        if (reduceMotion.matches) previous.hidden = true;
        else {
            previous.animate([{opacity:1}, {opacity:0, transform:`translateX(${-20 * direction}px)`}],
                {duration:160, easing:"ease-in"}).finished.then(() => {
                if (scenes[at] !== previous) previous.hidden = true;
            });
        }
        at = root.dataset.at = name;
        const scene = scenes[name];
        scene.inert = scene.hidden = false;
        scene.scrollTop = 0;
        scene.querySelector(".onboard-pane")?.scrollTo(0, 0);
        syncProgress();
        if (name === "drive") selectBrand(brand);
        if (name === "folders") folders.open();
        if (name === "tmdb") {
            root.querySelector("[data-login-again]").hidden = Boolean(cloudInfo);
            showResult("tmdb", metadata?.message && !metadata.ok ? metadata : null);
        }
        if (name === "done") showCompletion();
        if (!reduceMotion.matches) {
            [...scene.children].forEach((node, i) => node.animate([
                {opacity:0, transform:`translateX(${24 * direction}px)`}, {opacity:1, transform:"none"},
            ], {duration:560, delay:120 + 50 * i, easing:"cubic-bezier(.16,1,.3,1)", fill:"backwards"}));
        }
        const title = scene.querySelector(".onboard-title");
        title.tabIndex = -1;
        title.focus({preventScroll:true});
    }

    back.onclick = () => go({drive:"welcome", tmdb:"drive", folders:includeMetadata ? "tmdb" : "drive"}[at]);
    nextButton.onclick = () => {
        if (at === "welcome") go("drive");
        else if (at === "drive") afterDrive();
        else if (at === "tmdb") go("folders");
        else if (at === "folders") finish();
        else location.replace(nextUrl);
    };
    root.querySelector("[data-providers]").onclick = () => {
        includeMetadata = true;
        go("tmdb");
    };
    root.querySelector("[data-add-drive]").onclick = () => go("drive");

    // ------------------------------------------------------------ 结果显示

    function showResult(service, result) {
        const selector = `[data-result="${service}"]`;
        const box = root.querySelector(selector);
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

    // 资料检测与网盘授权并行。已有通道可用时，允许从目录页主动打开资料设置。
    async function afterDrive() {
        if (at !== "drive" || busy) return;
        const notice = root.querySelector("[data-probing]");
        setBusy(true);
        notice.hidden = false;
        await initialLoad;
        await tmdbCheck;
        notice.hidden = true;
        setBusy(false);
        const check = !metadata?.ok || (ratingsKey.value.trim() && !ratingsOk);
        if (check) includeMetadata = true;
        go(check ? "tmdb" : "folders");
    }

    tmdbButton.onclick = async () => {
        if (busy) return;
        const key = ratingsKey.value.trim();
        setBusy(true, tmdbButton);
        showResult("tmdb", null);
        showResult("mdblist", null);
        const [info, scores] = await Promise.all([
            post("/setup/test/tmdb", payload({ with_posters: !postersShown })),
            key ? post("/setup/test/mdblist", { MDBLIST_APIKEY: key }) : null,
        ]);
        metadata = info;
        ratingsOk = !!scores?.ok;
        tmdbResult(info);
        showResult("tmdb", info);
        showResult("mdblist", scores);
        const valid = info.ok && (!key || ratingsOk);
        if (valid && !reduceMotion.matches) await new Promise(resolve => setTimeout(resolve, 480));
        setBusy(false, tmdbButton);
        if (valid) go("folders");
        else root.querySelector(".onboard-result.is-fail")?.scrollIntoView({block:"nearest"});
    };
    root.querySelector("[data-login-again]").onclick = () => {
        field("TMDB_TOKEN").value = "";
        field("TMDB_PROXY").value = state?.values.TMDB_PROXY || "";
        field("image_proxy").checked = false;
        metadata = null;
        includeMetadata = Boolean(ratingsKey.value.trim());
        go("welcome");
        if (state?.metadata_source) checkMetadata();
    };

    // 网盘侧只切换可见字段。保存、扫码、OAuth 和 AList 导入仍由 drives.js 处理。
    const track = root.querySelector("[data-picker-track]");
    const brands = [...track.querySelectorAll("[data-brand]")];
    const methods = root.querySelector("[data-methods]");
    const driveForm = root.querySelector("[data-drive-form]");
    const kindSelect = driveForm.querySelector("[data-drive-kind]");
    const saveButton = driveForm.querySelector("[data-drive-save]");
    const importBox = root.querySelector("[data-drive-import-inline]");
    const fieldsOf = kind => driveForm.querySelector(`[data-drive-fields="${kind}"]`);
    let brand = brands[0];

    function moveHighlight() {
        const glide = track.querySelector(".drive-glide");
        glide.style.width = brand.offsetWidth + "px";
        glide.style.height = brand.offsetHeight + "px";
        glide.style.transform = `translate(${brand.offsetLeft}px, ${brand.offsetTop}px)`;
    }

    function selectBrand(item, reconnect = false) {
        brand = item;
        for (const node of brands) {
            node.setAttribute("aria-checked", String(node === item));
            node.tabIndex = node === item ? 0 : -1;
        }
        moveHighlight();
        if (item.dataset.connected && !reconnect) {
            driveForm.dispatchEvent(new Event("drive-stop"));
            driveForm.hidden = importBox.hidden = true;
            const retry = el("button", "btn onboard-link", "重新连接");
            retry.type = "button";
            retry.onclick = () => selectBrand(item, true);
            methods.replaceChildren(el("strong", "", item.title + "已连接"), retry);
            return;
        }
        const [main, alternate] = item.dataset.kinds.split(" ");
        const fields = fieldsOf(main);
        const label = {qr:"扫码登录", oauth:"网页授权", form:alternate ? "账号密码" : item.title};
        const options = [{kind:main, label:label[fields.dataset.login]}];
        if (alternate) options.push({kind:alternate, label:item.dataset.altLabel.replace(/^改用\s*/, "")});
        if (item.dataset.brand === "alist") options.push({kind:"import", label:"导入配置"});
        if (fields.querySelector("[data-setup-more]")) options.push({kind:main, manual:true, label:"手动填写"});
        methods.replaceChildren();
        for (const option of options) {
            const button = el("button", "btn", option.label);
            button.type = "button";
            button.onclick = () => showMethod(option, button);
            methods.append(button);
        }
        if (options.length === 1) methods.replaceChildren(el("strong", "", item.title));
        showMethod(options[0], methods.firstElementChild);
    }

    function showMethod({kind, manual}, selected) {
        for (const button of methods.querySelectorAll("button")) button.setAttribute("aria-pressed", String(button === selected));
        driveForm.hidden = kind === "import";
        importBox.hidden = !driveForm.hidden;
        driveForm.querySelector("[data-drive-result]").replaceChildren();
        methods.parentElement.scrollTop = 0;
        if (driveForm.hidden) {
            driveForm.dispatchEvent(new Event("drive-stop"));
            return;
        }
        kindSelect.value = kind;
        kindSelect.dispatchEvent(new Event("change"));
        const fields = fieldsOf(kind);
        const login = fields.dataset.login;
        const edit = manual || login === "form";
        fields.querySelector("[data-setup-primary]")?.toggleAttribute("hidden", !!manual);
        fields.querySelector("[data-setup-more]")?.toggleAttribute("hidden", !manual);
        fields.querySelector("[data-setup-advanced]")?.toggleAttribute("hidden", !edit);
        saveButton.hidden = !edit;
        if (!edit && login === "qr") fields.querySelector("[data-drive-qr-start]").click();
        if (!reduceMotion.matches) fields.animate([{opacity:0, transform:"translateY(10px)"}, {opacity:1, transform:"none"}],
            {duration:420, easing:"cubic-bezier(.16,1,.3,1)"});
    }

    track.onclick = event => {
        const item = event.target.closest("[data-brand]");
        if (item && item !== brand) selectBrand(item);
    };
    track.onkeydown = event => {
        const delta = {ArrowRight:1, ArrowLeft:-1, ArrowDown:4, ArrowUp:-4}[event.key];
        if (!delta) return;
        event.preventDefault();
        selectBrand(brands[(brands.indexOf(brand) + delta + brands.length) % brands.length]);
        brand.focus();
    };
    new ResizeObserver(moveHighlight).observe(track);
    root.querySelectorAll("details").forEach(details => details.addEventListener("toggle", () => {
        if (details.open) (details.closest("[data-drive-form]") ? saveButton : details).scrollIntoView({
            block:"nearest", behavior:reduceMotion.matches ? "auto" : "smooth",
        });
    }));
    useExistingButton.onclick = afterDrive;
    function rememberDrive(item, mount, recent) {
        if (!item) return;
        if (!item.dataset.connected) {
            item.dataset.connected = "true";
            item.append(window.appIcon("check", "drive-linked"));
        }
        folders.remember(mount, item.querySelector(".drive-picker-logo").firstElementChild, recent);
    }
    document.addEventListener("drive-saved", event => {
        if (!event.detail.results) {
            const {mount, kind} = event.detail;
            rememberDrive(brands.find(item => item.dataset.kinds.split(" ").includes(kind)), mount, true);
        }
        useExistingButton.hidden = false;
        syncProgress();
        afterDrive();
    });

    // ------------------------------------------------------------ 海报墙

    const wall = root.querySelector(".onboard-wall");
    const covers = new Map(tiles.map(tile => [tile.firstElementChild.src, tile.firstElementChild]));
    let previous = new Set();

    function showPosters(names) {
        if (!names.length || postersShown) return;
        postersShown = true;
        // 在线海报只加入候选池，下载完成和登录回调都不主动触发整墙换图。
        for (const name of new Set(names)) {
            const img = new Image();
            img.alt = "";
            img.onload = () => covers.set(img.src, img);
            img.src = `/setup/poster/w342/${encodeURIComponent(name)}`;
        }
    }

    function takeRandom(items) {
        return items.splice(Math.floor(Math.random() * items.length), 1)[0];
    }

    async function flip(tile, next, delay) {
        const face = "perspective(850px) rotateY(0deg)";
        const turn = tile.animate({ transform: [face, "perspective(850px) rotateY(90deg)"] },
            { duration: 460, delay, easing: "ease-in", fill: "forwards" });
        await turn.finished;
        tile.replaceChildren(next.cloneNode());
        turn.cancel();
        tile.animate({ transform: ["perspective(850px) rotateY(-90deg)", face] },
            { duration: 460, easing: "ease-out" });
    }

    function flipGroup() {
        if (at !== "welcome" || document.hidden || reduceMotion.matches) return;
        const bounds = wall.getBoundingClientRect();
        const visible = tiles.filter(tile => {
            const { x, y, width, height } = tile.getBoundingClientRect();
            return x + width / 2 > bounds.width * .5 && x + width / 2 < bounds.right &&
                y + height / 2 > bounds.top && y + height / 2 < Math.min(bounds.bottom, innerHeight);
        });
        const used = new Set(visible.map(tile => tile.firstElementChild.src));
        const pool = [...covers.values()].filter(img => img.naturalWidth && !used.has(img.src));
        const candidates = visible.filter(tile => !previous.has(tile) && !tile.getAnimations().length);
        const count = Math.min(Math.random() < .5 ? 3 : 4, candidates.length);
        previous = new Set();
        for (let i = 0; i < count; i++) {
            const tile = takeRandom(candidates);
            previous.add(tile);
            // 高窗可能同时看见全部离线海报，候选用尽时仍保证每次换成不同的图。
            const options = pool.length ? pool : [...covers.values()].filter(img =>
                img.naturalWidth && img.src !== tile.firstElementChild.src);
            if (options.length) flip(tile, takeRandom(options), i * 90);
        }
    }
    window.setInterval(flipGroup, 1750);

    function tmdbResult(result) {
        root.querySelector("[data-image-warning]").hidden = !result.ok || result.image_ok !== false;
        if (result.ok && result.image_ok !== false) showPosters(result.posters || []);
    }

    async function finish() {
        if (busy) return;
        setBusy(true, nextButton);
        showResult("save", null);
        const data = payload();
        const key = ratingsKey.value.trim();
        // 留空不传开关，避免覆盖之前保存的个人密钥或账号权益。
        if (key && ratingsOk) {
            data.mdblist_enabled = true;
            data.MDBLIST_APIKEY = key;
        }
        data.scan_roots = [...folders.selected.keys()];
        data.auto_import_roots = data.scan_roots.filter(path => folders.selected.get(path));
        const result = await post("/setup/save", data);
        setBusy(false, nextButton);
        if (!result.ok) {
            showResult("save", result);
            return;
        }
        if (data.auto_import_roots.length) {
            try { sessionStorage.setItem("onboard-import", "1"); } catch {}
        }
        nextUrl = result.next;
        go("done");
    }

    function showCompletion() {
        root.querySelectorAll(".onboard-drift").forEach(node => {
            const position = getComputedStyle(node).translate;
            node.style.animation = "none";
            if (!reduceMotion.matches) node.animate([{translate:position}, {translate:"0 0"}],
                {duration:1500, easing:"cubic-bezier(.16,1,.3,1)"});
        });
        const text = root.querySelector("[data-scan]");
        const spinner = scenes.done.querySelector(".spinner-border");
        const title = scenes.done.querySelector("h2");
        if (!folders.selected.size) {
            title.textContent = "已经准备好了";
            text.textContent = "影视目录可以稍后在设置中添加。";
            return;
        }
        async function update() {
            try {
                const response = await fetch("/manager/tasks", {cache:"no-store"});
                const {tasks} = await response.json();
                const scan = tasks.find(task => task.kind === "scan");
                const active = tasks.some(task => task.kind === "import" && ["queued","running","waiting"].includes(task.state));
                let message = "已保存影视目录，可在片库中查看任务。";
                if (scan?.state === "running") {
                    message = scan.phase === "recognizing" ? "正在识别影片" : "正在扫描目录";
                    if (scan.total) message += ` · ${scan.done} / ${scan.total}`;
                } else if (scan && ["failed", "partial", "cancelled"].includes(scan.state)) {
                    message = "扫描未全部完成，请在片库的任务列表中查看。";
                } else if (active) message = "正在导入影片，可以先进入片库。";
                else if (scan?.state === "complete") message = "扫描完成，可以进入片库查看结果。";
                text.textContent = message;
                spinner.hidden = !(active || scan?.state === "running");
                if (!spinner.hidden) setTimeout(update, 1800);
            } catch {
                spinner.hidden = true;
                text.textContent = "目录已保存，进入片库后可查看进度。";
            }
            if (spinner.hidden) title.textContent = "已经准备好了";
        }
        text.textContent = "正在读取任务进度";
        spinner.hidden = false;
        update();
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
        for (const drive of state.drives || []) {
            if (!drive.enabled) continue;
            useExistingButton.hidden = false;
            const item = brands.find(node => node.dataset.kinds.split(" ").includes(drive.kind));
            rememberDrive(item, drive.mount, false);
        }
        if (state.metadata_source && !state.saved.TMDB_TOKEN) field("TMDB_TOKEN").placeholder = "留空使用已有资料来源";
        syncProgress();
        if (!cloudInfo) showAccount(state.cloud);
        if (state.metadata_source || cloudInfo?.signed_in) checkMetadata();
        else metadata = { ok: false, need_token: true };
    }

    form.addEventListener("input", event => {
        if (event.target === ratingsKey) {
            ratingsOk = false;
            showResult("mdblist", null);
            syncProgress();
            return;
        }
        if (!metadataFields.includes(event.target.name)) return;
        tmdbCheck = Promise.resolve();
        metadata = null;
        syncProgress();
        showResult("tmdb", null);
    });
    form.addEventListener("keydown", event => {
        if (event.key !== "Enter" || !event.target.matches("input:not([type=checkbox])")) return;
        if (event.defaultPrevented || busy) return;
        event.preventDefault();
        if (event.target === pairCode) pairSubmit.click();
        else if (at === "drive" && !saveButton.hidden && !driveForm.hidden) saveButton.click();
        else if (at === "tmdb") tmdbButton.click();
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
    syncProgress();
    const initialLoad = load().catch(() => window.showAppToast?.("无法读取当前状态，请刷新页面。", "danger"));
})();
