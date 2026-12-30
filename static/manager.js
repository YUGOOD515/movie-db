// Media manager: rating refresh progress (status bar) and artwork picking.
(() => {
    // Progress belongs to the global sidebar; this page only submits the action.
    const ratingButton = document.querySelector("[data-rating-refresh]");
    window.addEventListener('tasks:update', event => {
        if (ratingButton) ratingButton.disabled = event.detail.tasks.some(task => task.id === 'rating' && task.state === 'running');
    });
    ratingButton?.addEventListener('click', async () => {
        ratingButton.disabled = true;
        try {
            const response = await fetch(ratingButton.dataset.startUrl, {method:'POST'});
            if (!response.ok) throw new Error('评分刷新启动失败');
            window.TaskCenter?.refresh();
        } catch (error) { ratingButton.disabled = false; window.showAppToast?.(error.message,'danger'); }
    });

    // 概览卡片：点选图片即时试用，未保存的修改统一显示在底部状态栏（放弃 / 保存）。
    const dirtyCards = new Set();
    const phonePicker = document.getElementById("artwork-picker");

    function syncArtworkBar() {
        if (!window.StatusBar) return;
        if (!dirtyCards.size) {
            window.StatusBar.clear("artwork");
            return;
        }
        const names = [...dirtyCards].map((card) => card.dataset.name).filter(Boolean);
        window.StatusBar.pending("artwork", {
            text: phonePicker ? `${dirtyCards.size} 部未保存` :
                dirtyCards.size === 1 && names[0] ? `《${names[0]}》的图片有未保存的修改` : `${dirtyCards.size} 部作品的图片有未保存的修改`,
            discard: { run: () => [...dirtyCards].forEach((card) => card.artwork.discard()) },
            save: { label: dirtyCards.size > 1 ? `保存 ${dirtyCards.size} 部` : "保存", run: saveAllArtwork },
        });
    }

    async function saveAllArtwork() {
        const cards = [...dirtyCards];
        window.StatusBar?.progress("artwork", { text: "正在保存图片", done: 0, total: cards.length });
        let saved = 0;
        const failed = [];
        for (const card of cards) {
            if (await card.artwork.save()) saved += 1;
            else failed.push(card);
            window.StatusBar?.progress("artwork", { text: "正在保存图片", done: saved + failed.length, total: cards.length });
        }
        if (failed.length) {
            window.StatusBar?.clear("artwork");
            window.StatusBar?.result("artwork-result", { tone: "danger", text: `${failed.length} 部作品的图片保存失败`, duration: 0, action: { label: "重试", run: saveAllArtwork } });
            syncArtworkBar();
        } else {
            window.StatusBar?.clear("artwork");
            window.StatusBar?.result("artwork-result", { tone: "success", text: saved > 1 ? `已保存 ${saved} 部作品的图片` : "图片已保存", duration: 3000 });
        }
    }

    window.addEventListener("beforeunload", (event) => {
        if (dirtyCards.size) {
            event.preventDefault();
            event.returnValue = "";
        }
    });

    document.querySelectorAll(".overview-card").forEach((card) => {
        const form = card.querySelector(".overview-card-form");
        if (!form) {
            return;
        }
        // 记录初始预览，放弃修改时原样恢复。
        const originals = new Map();
        card.querySelectorAll("[data-preview-type]").forEach((image) => {
            originals.set(image, { src: image.dataset.phoneSrc ?? image.getAttribute("src"), hidden: image.classList.contains("d-none") });
        });
        // 保存原图按钮跟随当前预览的那张图。
        const downloads = new Map();
        card.querySelectorAll("[data-artwork-download]").forEach((link) => downloads.set(link, link.getAttribute("href")));

        function setOptionState(option, status) {
            const statusSpan = option.querySelector(".artwork-option-status");
            if (statusSpan) {
                statusSpan.textContent = status;
            }
            const checkBadge = option.querySelector(".artwork-poster-check");
            if (checkBadge) {
                checkBadge.classList.toggle("d-none", status !== "当前使用" && status !== "试用中");
            }
        }

        // Android moves these same buttons into the shared dialog while editing.
        const options = [...card.querySelectorAll("[data-artwork-option]")];
        function markOptions(imageType, chosen) {
            options.filter(option => option.dataset.type === imageType).forEach((option) => {
                const active = option.dataset.position === chosen;
                option.classList.toggle("active", active);
                option.setAttribute("aria-pressed", String(active));
                if (active) setOptionState(option, chosen === "1" ? "当前使用" : "试用中");
                else setOptionState(option, option.dataset.position === "1" ? "原首选" : "点击试用");
            });
        }

        function refreshDirty() {
            const changed = [...form.querySelectorAll("[data-artwork-input]")].some((input) => input.value !== "1");
            if (changed) dirtyCards.add(card);
            else dirtyCards.delete(card);
            card.classList.toggle("has-pending", changed);
            syncArtworkBar();
        }

        options.forEach((option) => {
            option.addEventListener("click", () => {
                const imageType = option.dataset.type;
                const preview = card.querySelector(`[data-preview-type="${imageType}"]`);
                if (preview && option.dataset.src) {
                    preview.src = option.dataset.src;
                    preview.classList.remove("d-none");
                    preview.parentElement?.querySelector(".image-fallback")?.classList.add("d-none");
                }
                const download = card.querySelector(`[data-artwork-download="${imageType}"]`);
                if (download && option.dataset.original) download.href = option.dataset.original;
                const input = form.querySelector(`[data-artwork-input="${imageType}"]`);
                if (input) input.value = option.dataset.position;
                markOptions(imageType, option.dataset.position);
                refreshDirty();
            });
        });

        function discard() {
            originals.forEach((state, image) => {
                image.setAttribute("src", state.src || "");
                image.classList.toggle("d-none", state.hidden);
            });
            downloads.forEach((href, link) => link.setAttribute("href", href));
            form.querySelectorAll("[data-artwork-input]").forEach((input) => {
                input.value = "1";
                markOptions(input.dataset.artworkInput, "1");
            });
            refreshDirty();
        }

        // 服务端把选中的图片换到第 1 位，这里同步页面状态。
        function syncAfterSave() {
            form.querySelectorAll("[data-artwork-input]").forEach((input) => {
                const position = input.value;
                if (position === "1") {
                    return;
                }
                const imageType = input.dataset.artworkInput;
                const chosen = options.find(option => option.dataset.type === imageType && option.dataset.position === position);
                const previous = options.find(option => option.dataset.type === imageType && option.dataset.position === "1");
                if (chosen) chosen.dataset.position = "1";
                if (previous) previous.dataset.position = position;
                input.value = "1";
                markOptions(imageType, "1");
            });
            originals.forEach((state, image) => {
                state.src = image.getAttribute("src");
                state.hidden = image.classList.contains("d-none");
            });
            downloads.forEach((_, link) => downloads.set(link, link.getAttribute("href")));
            refreshDirty();
        }

        async function save() {
            try {
                // Titles can have posters but no logos or backdrops. Only submit edits.
                const body = new FormData(form);
                form.querySelectorAll("[data-artwork-input]").forEach(input => {
                    if (input.value === "1") body.delete(input.name);
                });
                const response = await fetch(form.action, { method: "POST", body });
                if (!response.ok) {
                    throw new Error(`HTTP ${response.status}`);
                }
                syncAfterSave();
                return true;
            } catch {
                return false;
            }
        }

        card.artwork = { discard, save };
        form.addEventListener("submit", (event) => {
            event.preventDefault();
            if (dirtyCards.has(card)) saveAllArtwork();
        });
    });

    // Plus 在线全量海报检索与即时下载替换
    const remoteModalEl = document.querySelector("[data-remote-artwork-modal]");
    if (remoteModalEl) {
        const remoteTitle = remoteModalEl.querySelector("[data-remote-title]");
        const remoteControls = remoteModalEl.querySelector("[data-remote-controls]");
        const remoteStatus = remoteModalEl.querySelector("[data-remote-status]");
        const remoteGrid = remoteModalEl.querySelector("[data-remote-grid]");
        let currentCard = null, currentTitleId = "", currentData = null, activeKind = "posters", activeLang = "all";
        const KIND_TO_DB = { posters: "poster", backdrops: "landscape_poster", logos: "logo" };

        function renderRemoteGrid() {
            if (!currentData) return;
            const list = (currentData[activeKind] || []).filter((item) => {
                if (activeLang === "all") return true;
                if (activeLang === "null") return item.language === null || item.language === "";
                return item.language === activeLang;
            });
            remoteGrid.replaceChildren();
            if (!list.length) {
                remoteStatus.textContent = "该筛选条件下暂无候选图片。";
                return;
            }
            remoteStatus.textContent = `共 ${list.length} 张候选图片，点击即可下载并替换为主图。`;
            const isPoster = activeKind === "posters";
            const size = isPoster ? "w342" : "w500";
            for (const item of list) {
                const col = document.createElement("div");
                col.className = isPoster ? "col-6 col-sm-4 col-md-3 col-lg-2" : "col-12 col-sm-6 col-lg-4";
                const btn = document.createElement("button");
                btn.type = "button";
                btn.className = "btn p-0 w-100 text-start border rounded-3 overflow-hidden bg-body-tertiary";
                const img = document.createElement("img");
                img.className = `w-100 d-block ${activeKind === "logos" ? "object-fit-contain p-2" : "object-fit-cover"}`;
                img.style.aspectRatio = isPoster ? "2 / 3" : "16 / 9";
                img.loading = "lazy";
                img.src = `/manager/artwork/remote-thumb?size=${size}&path=${encodeURIComponent(item.file_path)}`;
                const meta = document.createElement("div");
                meta.className = "px-2 py-1 small text-body-secondary d-flex justify-content-between";
                meta.textContent = `${item.language || "无字"} · ${item.width}×${item.height}`;
                btn.append(img, meta);
                btn.addEventListener("click", () => applyRemote(item.file_path, btn));
                col.append(btn);
                remoteGrid.append(col);
            }
        }

        async function applyRemote(filePath, button) {
            button.disabled = true;
            remoteStatus.textContent = "正在下载并更新主图…";
            try {
                const resp = await fetch(`/manager/${encodeURIComponent(currentTitleId)}/artwork/remote`, {
                    method: "POST",
                    headers: { "Content-Type": "application/json", Accept: "application/json" },
                    body: JSON.stringify({ artwork_type: KIND_TO_DB[activeKind], file_path: filePath }),
                });
                const data = await resp.json();
                if (!resp.ok || !data.ok) throw new Error(data.message || "更新失败");
                const preview = currentCard?.querySelector(`[data-preview-type="${activeKind}"]`);
                if (preview && data.src) {
                    preview.src = data.src;
                    preview.classList.remove("d-none");
                    preview.parentElement?.querySelector(".image-fallback")?.classList.add("d-none");
                }
                const dl = currentCard?.querySelector(`[data-artwork-download="${activeKind}"]`);
                if (dl && data.original) dl.href = data.original;
                window.showAppToast?.("在线图片已下载并设为当前主图", "success");
                bootstrap.Modal.getInstance(remoteModalEl)?.hide();
            } catch (err) {
                remoteStatus.textContent = err.message;
                button.disabled = false;
            }
        }

        remoteModalEl.querySelectorAll("[data-remote-kind]").forEach((btn) => {
            btn.addEventListener("click", () => {
                activeKind = btn.dataset.remoteKind;
                remoteModalEl.querySelectorAll("[data-remote-kind]").forEach((b) => b.classList.toggle("active", b === btn));
                renderRemoteGrid();
            });
        });
        remoteModalEl.querySelectorAll("[data-remote-lang]").forEach((btn) => {
            btn.addEventListener("click", () => {
                activeLang = btn.dataset.remoteLang;
                remoteModalEl.querySelectorAll("[data-remote-lang]").forEach((b) => b.classList.toggle("active", b === btn));
                renderRemoteGrid();
            });
        });

        document.querySelectorAll("[data-remote-artwork-open]").forEach((trigger) => {
            trigger.addEventListener("click", async () => {
                currentCard = trigger.closest(".overview-card");
                currentTitleId = trigger.dataset.titleId || "";
                remoteTitle.textContent = `《${trigger.dataset.titleName || ""}》在线全量图库`;
                currentData = null;
                remoteControls.hidden = true;
                remoteGrid.replaceChildren();
                remoteStatus.textContent = "正在从云端拉取 TMDB 全部候选图片…";
                bootstrap.Modal.getOrCreateInstance(remoteModalEl).show();
                try {
                    const resp = await fetch(`/manager/${encodeURIComponent(currentTitleId)}/artwork/remote`);
                    const data = await resp.json();
                    if (!resp.ok || !data.ok) {
                        remoteStatus.innerHTML = "";
                        const msg = document.createTextNode(`${data.message || "无法获取在线图库"} `);
                        const link = document.createElement("a");
                        link.href = "/settings#cloud";
                        link.textContent = "前往设置 → 云服务";
                        remoteStatus.append(msg, link);
                        return;
                    }
                    currentData = data;
                    remoteControls.hidden = false;
                    renderRemoteGrid();
                } catch {
                    remoteStatus.textContent = "无法连接本机服务，请稍后重试。";
                }
            });
        });
    }
})();
