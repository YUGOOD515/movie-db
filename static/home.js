// 首页主视觉：三页电影海报引导、极简空库落点页、Embla 淡入淡出轮播，以及全屏沉浸式海报墙。
(() => {
    const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
    try { sessionStorage.removeItem("onboard-import"); } catch {}

    // -----------------------------------------------------------------------
    // 三页电影海报式新手引导（首次配置完 / 空库首访）
    // -----------------------------------------------------------------------
    const posterGuide = document.querySelector("[data-poster-guide-root]");
    if (posterGuide) {
        const SVG_NS = "http://www.w3.org/2000/svg";
        const DESKTOP_RATIO = 16 / 9;
        const NARROW_RATIO = 4 / 5;
        const NARROW_CROP_X = NARROW_RATIO / DESKTOP_RATIO; // 0.45：窄屏裁取左侧 4:5
        const SLIDES = [
            {
                title: "侧边栏",
                body: "点左上角打开，切换页面和深浅主题。",
                focuses: [
                    { x: 0.0156, y: 0.0278, w: 0.2, h: 0.9444, shape: "rect", rx: 24 },
                    { x: 0.1773, y: 0.9042, w: 0.0281, h: 0.05, shape: "circle", label: "深浅主题", tagPos: "right", clearPrimaryRight: true },
                ],
            },
            {
                title: "AI 导入助手",
                body: "点左上角圆钮查看进度，认错的影片也在这里改。",
                focuses: [
                    { x: 0.0516, y: 0.0944, w: 0.30, h: 0.488, shape: "rect", rx: 20 },
                ],
            },
            {
                title: "个性化",
                body: "给喜欢的作品更换海报和背景图。",
                focuses: [
                    { x: 0.0600, y: 0.2340, w: 0.2860, h: 0.2850, shape: "rect", rx: 16 },
                ],
            },
        ];

        const stage = posterGuide.querySelector("[data-pg-stage]");
        const scrimEl = posterGuide.querySelector("[data-pg-scrim]");
        const spotLayer = posterGuide.querySelector("[data-pg-spot]");
        const focusLayer = posterGuide.querySelector("[data-pg-focus]");
        const ambientImgs = [...posterGuide.querySelectorAll("[data-pg-ambient]")];
        const sharpImgs = [...posterGuide.querySelectorAll("[data-pg-img]")];
        const copyBox = posterGuide.querySelector("[data-pg-copy]");
        const titleEl = posterGuide.querySelector("[data-pg-title]");
        const bodyEl = posterGuide.querySelector("[data-pg-body]");
        const stepsWrap = posterGuide.querySelector("[data-pg-steps]");
        const stepDots = [...posterGuide.querySelectorAll(".poster-guide-step")];
        const nextBtn = posterGuide.querySelector("[data-pg-next]");
        const completeUrl = posterGuide.dataset.completeUrl || "/guide/complete";

        let index = 0;
        let lockUntil = 0;
        let finishing = false;
        let timers = [];
        let isNarrowCrop = false;

        function clearTimers() {
            timers.forEach((id) => window.clearTimeout(id));
            timers = [];
        }

        function after(ms, fn) {
            const id = window.setTimeout(fn, ms);
            timers.push(id);
            return id;
        }

        function svgEl(tag, attrs = {}) {
            const node = document.createElementNS(SVG_NS, tag);
            for (const [k, v] of Object.entries(attrs)) node.setAttribute(k, String(v));
            return node;
        }

        function buildAmbientScrim(sh, shortWide) {
            if (!scrimEl) return;
            if (shortWide) {
                scrimEl.style.background =
                    "linear-gradient(to right, rgba(16,17,20,0.36) 0%, rgba(16,17,20,0.424) 48%, rgba(16,17,20,0.584) 60%, rgba(16,17,20,0.776) 74%, rgba(16,17,20,0.936) 88%, #101114 100%)";
                return;
            }
            // 从截图高度 70% 处开始，到截图底边下方 160px 以 S 曲线（0/.10/.35/.65/.90/1）归于 #101114
            const ambH = sh + 160;
            const y0 = sh * 0.7;
            const span = ambH - y0;
            const stops = [
                [0, 0.36],
                [y0, 0.36],
                [y0 + span * 0.2, 0.424],
                [y0 + span * 0.4, 0.584],
                [y0 + span * 0.6, 0.776],
                [y0 + span * 0.8, 0.936],
                [ambH, 1],
            ];
            const parts = stops.map(([y, a]) => `rgba(16,17,20,${a}) ${((y / ambH) * 100).toFixed(2)}%`);
            scrimEl.style.background = `linear-gradient(to bottom, ${parts.join(", ")})`;
        }

        function layoutStage() {
            if (!stage) return;
            const vw = window.innerWidth;
            const vh = window.innerHeight;
            const shortWide = vh < 560 && vw >= 768;
            isNarrowCrop = vw < 768;
            const ratio = isNarrowCrop ? NARROW_RATIO : DESKTOP_RATIO;

            let sw, sh;
            if (shortWide) {
                const availW = vw * 0.6;
                sh = Math.min(vh, availW / DESKTOP_RATIO);
                sw = sh * DESKTOP_RATIO;
            } else if (isNarrowCrop) {
                const panelH = 238;
                const maxH = Math.max(240, vh - panelH);
                sh = Math.min(vw / ratio, maxH);
                sw = sh * ratio;
            } else {
                const panelH = 224;
                const maxH = Math.max(240, vh - panelH);
                sh = Math.min(vw / ratio, maxH, 1664 / ratio);
                sw = sh * ratio;
            }
            sw = Math.round(sw);
            sh = Math.round(sh);
            stage.style.width = `${sw}px`;
            stage.style.height = `${sh}px`;
            stage.classList.toggle("is-full-width", !shortWide && sw >= vw - 2);
            buildAmbientScrim(sh, shortWide);
            renderFocus(index, { instant: true });
        }

        function renderFocus(idx, { instant = false } = {}) {
            if (!stage || !spotLayer || !focusLayer) return;
            const w = stage.clientWidth;
            const h = stage.clientHeight;
            if (!w || !h) return;

            const items = SLIDES[idx]?.focuses || [];
            spotLayer.innerHTML = "";
            focusLayer.innerHTML = "";

            const sharpImg = sharpImgs[idx];
            const imgSrc = sharpImg?.currentSrc || sharpImg?.getAttribute("src") || sharpImg?.dataset?.src || "";
            const imgW = isNarrowCrop ? h * DESKTOP_RATIO : w;
            const xScale = isNarrowCrop ? (1 / NARROW_CROP_X) : 1;
            const refScale = imgW / 1280;

            // 未压暗、未羽化的焦点原图裁切层：保护贴边焦点不被边缘羽化冲淡
            const clipId = `pg-clip-${idx}-${Date.now()}`;
            const svg = svgEl("svg", { class: "poster-guide-spot-svg", viewBox: `0 0 ${w} ${h}` });
            const defs = svgEl("defs");
            const clipPath = svgEl("clipPath", { id: clipId });

            const ringNodes = [];
            const pulseNodes = [];
            const tagNodes = [];
            const pad = 6; // 屏幕像素固定外扩 6px
            let primaryRightEdge = 0;

            items.forEach((item, i) => {
                const primary = i === 0;
                const bx = item.x * w * xScale;
                const by = item.y * h;
                const bw = item.w * w * xScale;
                const bh = item.h * h;

                let rx, ry, rw, rh, radius;
                if (item.shape === "circle") {
                    const cx = bx + bw / 2;
                    const cy = by + bh / 2;
                    const r = Math.max(bw, bh) / 2;
                    clipPath.append(svgEl("circle", { cx, cy, r }));
                    const rr = r + pad;
                    rx = cx - rr;
                    ry = cy - rr;
                    rw = rr * 2;
                    rh = rr * 2;
                    radius = "50%";
                } else {
                    const cr = Math.max(6, (item.rx || 14) * refScale);
                    clipPath.append(svgEl("rect", { x: bx, y: by, width: bw, height: bh, rx: cr, ry: cr }));
                    rx = bx - pad;
                    ry = by - pad;
                    rw = bw + pad * 2;
                    rh = bh + pad * 2;
                    radius = `${Math.round(cr + pad)}px`;
                }

                if (primary) primaryRightEdge = rx + rw;

                const ring = document.createElement("span");
                ring.className = primary ? "poster-guide-ring" : "poster-guide-ring poster-guide-ring--secondary";
                ring.style.left = `${rx}px`;
                ring.style.top = `${ry}px`;
                ring.style.width = `${rw}px`;
                ring.style.height = `${rh}px`;
                ring.style.borderRadius = radius;
                focusLayer.append(ring);
                ringNodes.push(ring);

                if (primary) {
                    const pulse = document.createElement("span");
                    pulse.className = "poster-guide-pulse";
                    pulse.style.left = `${rx}px`;
                    pulse.style.top = `${ry}px`;
                    pulse.style.width = `${rw}px`;
                    pulse.style.height = `${rh}px`;
                    pulse.style.borderRadius = radius;
                    pulse.style.setProperty("--pg-pulse-sx", String((rw + 16) / Math.max(1, rw)));
                    pulse.style.setProperty("--pg-pulse-sy", String((rh + 16) / Math.max(1, rh)));
                    focusLayer.append(pulse);
                    pulseNodes.push(pulse);
                }

                if (item.label) {
                    const tag = document.createElement("span");
                    tag.className = "poster-guide-tag";
                    tag.textContent = item.label;
                    focusLayer.append(tag);
                    const tw = tag.offsetWidth || (item.label.length * 13 + 16);
                    const th = 24;
                    let tx = rx + rw + 8;
                    let ty = ry + rh / 2 - th / 2;
                    if (item.clearPrimaryRight && primaryRightEdge > 0) {
                        tx = Math.max(tx, primaryRightEdge + 8);
                    }
                    if (item.tagPos === "right-top") {
                        tx = rx + rw + 8;
                        ty = ry + 6;
                    } else if (item.tagPos === "bottom") {
                        tx = rx;
                        ty = ry + rh + 8;
                    } else if (item.tagPos === "top") {
                        tx = rx + rw / 2 - tw / 2;
                        ty = ry - th - 8;
                    } else if (item.tagPos === "left") {
                        tx = rx - tw - 8;
                        ty = ry + rh / 2 - th / 2;
                    }
                    // 标签距截图边缘至少 8px 且不进入下方文字区
                    tx = Math.min(w - tw - 8, Math.max(8, tx));
                    ty = Math.min(h - th - 8, Math.max(8, ty));
                    tag.style.left = `${Math.round(tx)}px`;
                    tag.style.top = `${Math.round(ty)}px`;
                    tagNodes.push(tag);
                }
            });

            if (items.length && imgSrc) {
                defs.append(clipPath);
                svg.append(defs);
                svg.append(svgEl("image", {
                    href: imgSrc,
                    x: 0,
                    y: 0,
                    width: imgW,
                    height: h,
                    preserveAspectRatio: "none",
                    "clip-path": `url(#${clipId})`,
                }));
                spotLayer.append(svg);
            }

            if (instant || reduceMotion.matches) {
                svg.classList.add("is-revealed");
                ringNodes.forEach((n) => n.classList.add("is-visible"));
                tagNodes.forEach((n) => n.classList.add("is-visible"));
                return;
            }

            // 按定案时序：200ms 焦点变亮(180ms) + 白环缩入(260ms) -> 280ms 标签淡入(160ms) -> 460ms 单次脉冲(600ms)
            after(200, () => {
                svg.classList.add("is-revealed");
                ringNodes.forEach((n) => n.classList.add("is-visible"));
            });
            after(280, () => {
                tagNodes.forEach((n) => n.classList.add("is-visible"));
            });
            after(460, () => {
                pulseNodes.forEach((n) => n.classList.add("is-running"));
            });
        }

        function ensureDecoded(idx) {
            const sharp = sharpImgs[idx];
            const amb = ambientImgs[idx];
            if (amb && amb.dataset.src) {
                amb.src = amb.dataset.src;
                amb.removeAttribute("data-src");
            }
            if (!sharp) return Promise.resolve();
            if (sharp.dataset.src) {
                sharp.src = sharp.dataset.src;
                sharp.removeAttribute("data-src");
            }
            if (sharp.complete && sharp.naturalWidth) return Promise.resolve();
            return typeof sharp.decode === "function"
                ? sharp.decode().catch(() => {})
                : new Promise((resolve) => {
                    sharp.addEventListener("load", resolve, { once: true });
                    sharp.addEventListener("error", resolve, { once: true });
                });
        }

        async function goTo(nextIdx) {
            const target = Math.max(0, Math.min(SLIDES.length - 1, nextIdx));
            if (target === index || finishing) return;
            const now = Date.now();
            if (now < lockUntil) return;

            await ensureDecoded(target);
            if (finishing) return;

            lockUntil = Date.now() + 300;
            clearTimers();
            index = target;

            sharpImgs.forEach((img, i) => img.classList.toggle("is-active", i === target));
            ambientImgs.forEach((img, i) => img.classList.toggle("is-active", i === target));
            stepDots.forEach((dot, i) => dot.classList.toggle("is-active", i === target));
            stepsWrap?.setAttribute("aria-label", `第 ${target + 1} 页，共 ${SLIDES.length} 页`);
            if (nextBtn) nextBtn.textContent = target === SLIDES.length - 1 ? "进入媒体库" : "下一步";

            const slide = SLIDES[target];
            if (reduceMotion.matches) {
                titleEl.textContent = slide.title;
                bodyEl.textContent = slide.body;
                renderFocus(target, { instant: true });
                return;
            }

            // 文字：旧文字 120ms 淡出，随后新文字淡入并上移 8px（240ms）
            copyBox.classList.remove("is-in", "is-enter");
            copyBox.classList.add("is-out");
            after(120, () => {
                titleEl.textContent = slide.title;
                bodyEl.textContent = slide.body;
                copyBox.classList.remove("is-out");
                copyBox.classList.add("is-enter");
                void copyBox.offsetWidth;
                copyBox.classList.remove("is-enter");
                copyBox.classList.add("is-in");
            });
            renderFocus(target, { instant: false });
        }

        async function finishGuide() {
            if (finishing || Date.now() < lockUntil) return;
            finishing = true;
            if (nextBtn) nextBtn.disabled = true;
            const req = fetch(completeUrl, { method: "POST", headers: { Accept: "application/json" } }).catch(() => {});
            if (!reduceMotion.matches) {
                posterGuide.classList.add("is-leaving");
                await Promise.all([req, new Promise((r) => window.setTimeout(r, 240))]);
            } else {
                await req;
            }
            location.reload();
        }

        nextBtn?.addEventListener("click", () => {
            if (index < SLIDES.length - 1) goTo(index + 1);
            else finishGuide();
        });

        document.addEventListener("keydown", (event) => {
            if (event.key === "ArrowLeft") {
                event.preventDefault();
                if (index > 0) goTo(index - 1);
            } else if (event.key === "ArrowRight") {
                event.preventDefault();
                // 第 3 页按右方向键不自动进入媒体库
                if (index < SLIDES.length - 1) goTo(index + 1);
            }
        });

        let touchX = 0;
        let touchY = 0;
        posterGuide.addEventListener("touchstart", (e) => {
            if (e.touches.length !== 1) return;
            touchX = e.touches[0].clientX;
            touchY = e.touches[0].clientY;
        }, { passive: true });
        posterGuide.addEventListener("touchend", (e) => {
            if (!e.changedTouches.length) return;
            const dx = e.changedTouches[0].clientX - touchX;
            const dy = e.changedTouches[0].clientY - touchY;
            if (Math.abs(dx) > 48 && Math.abs(dx) > Math.abs(dy) * 1.2) {
                if (dx < 0 && index < SLIDES.length - 1) goTo(index + 1);
                else if (dx > 0 && index > 0) goTo(index - 1);
            }
        }, { passive: true });

        window.addEventListener("resize", layoutStage);
        layoutStage();
        if (!reduceMotion.matches) renderFocus(0, { instant: false });
        // 空闲时预载第 2、3 张
        const warm = () => { ensureDecoded(1); ensureDecoded(2); };
        if ("requestIdleCallback" in window) window.requestIdleCallback(warm, { timeout: 1500 });
        else window.setTimeout(warm, 500);
        return;
    }

    // -----------------------------------------------------------------------
    // 极简空库落点页（看完引导后库仍为空）
    // -----------------------------------------------------------------------
    const fallback = document.querySelector("[data-empty-fallback]");
    if (fallback) {
        const iconBox = fallback.querySelector("[data-ef-icon]");
        const titleEl = fallback.querySelector("[data-ef-title]");
        const descEl = fallback.querySelector("[data-ef-desc]");
        const actionsEl = fallback.querySelector("[data-ef-actions]");

        const emptyKind = fallback.dataset.emptyKind || "no_drive";
        const sourcesUrl = fallback.dataset.sourcesUrl || "/settings#sources";
        const discoverUrl = fallback.dataset.discoverUrl || "/discover";
        const tasksUrl = fallback.dataset.tasksUrl || "/manager/tasks";

        let lastActionSig = "";
        let firstImportAt = 0;
        let maxTitles = 0;
        let pendingReload = false;
        let reloadTimer = 0;

        function setIcon(name, { warning = false, spinning = false } = {}) {
            iconBox.classList.toggle("is-warning", warning);
            iconBox.classList.toggle("is-spinning", spinning);
            if (iconBox.dataset.icon === name) return;
            iconBox.dataset.icon = name;
            const node = window.appIcon?.(name, "");
            if (node instanceof Node) iconBox.replaceChildren(node);
        }

        function openAssistant(event) {
            event.preventDefault();
            event.stopPropagation();
            document.querySelector("[data-task-orb]")?.click();
        }

        function renderActions(list) {
            const sig = list.map((b) => `${b.key}:${b.label}`).join("|");
            if (sig === lastActionSig) return;
            lastActionSig = sig;
            actionsEl.replaceChildren();
            for (const item of list) {
                const el = item.href ? document.createElement("a") : document.createElement("button");
                if (item.href) el.href = item.href;
                else {
                    el.type = "button";
                    el.addEventListener("click", item.onClick);
                }
                el.className = item.primary ? "btn media-primary-action" : "btn chip-btn";
                el.textContent = item.label;
                actionsEl.append(el);
            }
        }

        function panelOpen() {
            const panel = document.querySelector("[data-task-panel]");
            return Boolean(panel && !panel.hidden);
        }

        function tryAutoReload() {
            if (!pendingReload || document.hidden || panelOpen()) return;
            const now = Date.now();
            let lastAt = 0;
            try { lastAt = Number(sessionStorage.getItem("empty-auto-reload-at") || 0); } catch {}
            if (now - lastAt < 3000) return;
            try { sessionStorage.setItem("empty-auto-reload-at", String(now)); } catch {}
            location.reload();
        }

        function activeTask(t) {
            return t && (t.state === "running" || t.state === "queued" || t.state === "waiting");
        }

        function applyState(payload) {
            const tasks = Array.isArray(payload?.tasks) ? payload.tasks : [];
            const pipeline = payload?.pipeline || null;
            const pendingIssues = Number(payload?.pending_issues || 0);
            const hasActive = Boolean(payload?.active) || tasks.some(activeTask);
            const importCount = tasks.reduce((acc, t) => acc + (t.kind === "import" ? Number(t.core || 0) : 0), 0);
            const titles = Math.max(Number(pipeline?.titles || 0), importCount);
            const images = Number(pipeline?.images || 0);
            if (titles > maxTitles) maxTitles = titles;

            // 首部作品一入库就立刻进入媒体库（若主图正并发下载，最多等 1.5s 让首张海报/横图一起亮出）。
            if (maxTitles > 0) {
                if (!firstImportAt) firstImportAt = Date.now();
                if (images > 0 || !hasActive || Date.now() - firstImportAt >= 1500) {
                    pendingReload = true;
                    tryAutoReload();
                } else if (!reloadTimer) {
                    reloadTimer = window.setTimeout(() => {
                        reloadTimer = 0;
                        pendingReload = true;
                        tryAutoReload();
                    }, 1500);
                }
            }

            // 后台仍在扫描或导入时，始终保持平静顺畅的准备态，不把零星待核对项以错误形式抛到首页。
            if (hasActive) {
                setIcon("loader-circle", { spinning: true });
                titleEl.textContent = "正在准备你的媒体库";
                const hasImport = maxTitles > 0 || tasks.some((t) => t.kind === "import" && activeTask(t));
                const scan = tasks.find((t) => t.kind === "scan");
                if (hasImport) {
                    descEl.textContent = "首批影片与海报即将呈现";
                } else if (scan?.phase === "recognizing" || Number(pipeline?.recognized || 0) > 0) {
                    descEl.textContent = "正在识别片源并准备首批海报…";
                } else {
                    descEl.textContent = "正在扫描片源目录，影片入库后会立即呈现";
                }
                renderActions([
                    { key: "discover", label: "先去发现页逛逛", primary: false, href: discoverUrl },
                ]);
            } else if (pendingIssues > 0) {
                setIcon("sparkles");
                titleEl.textContent = `有 ${pendingIssues} 个文件需要一起确认`;
                descEl.textContent = "这些文件命名较特殊，打开 AI 导入助手即可批量匹配入库";
                renderActions([
                    { key: "confirm", label: "打开 AI 导入助手", primary: true, onClick: openAssistant },
                    { key: "discover", label: "去发现页逛逛", primary: false, href: discoverUrl },
                ]);
            } else if (emptyKind === "no_drive") {
                setIcon("hard-drive");
                titleEl.textContent = "还没有连接网盘";
                descEl.textContent = "连接后会自动识别并导入影片";
                renderActions([
                    { key: "sources", label: "前往片源与网盘", primary: true, href: sourcesUrl },
                    { key: "discover", label: "去发现页逛逛", primary: false, href: discoverUrl },
                ]);
            } else if (emptyKind === "no_root") {
                setIcon("folder");
                titleEl.textContent = "还没选择影视目录";
                descEl.textContent = "选好后会自动开始扫描";
                renderActions([
                    { key: "sources", label: "前往片源与网盘", primary: true, href: sourcesUrl },
                    { key: "discover", label: "去发现页逛逛", primary: false, href: discoverUrl },
                ]);
            } else {
                setIcon("folder-search");
                titleEl.textContent = "没有找到可导入的影片";
                descEl.textContent = "检查所选目录，或换一个目录再试";
                renderActions([
                    { key: "sources", label: "前往片源与网盘", primary: true, href: sourcesUrl },
                    { key: "discover", label: "去发现页逛逛", primary: false, href: discoverUrl },
                ]);
            }
        }

        window.addEventListener("tasks:update", (e) => applyState(e.detail));
        window.addEventListener("tasks:toggle", () => window.setTimeout(tryAutoReload, 50));
        document.addEventListener("visibilitychange", () => { if (!document.hidden) tryAutoReload(); });
        try {
            const cached = JSON.parse(sessionStorage.getItem("tasks-state") || "null");
            if (cached && typeof cached === "object") applyState(cached);
        } catch {}
        fetch(tasksUrl, { headers: { Accept: "application/json" } })
            .then((r) => (r.ok ? r.json() : null))
            .then((d) => { if (d) applyState(d); })
            .catch(() => {});
        return;
    }

    const hero = document.querySelector("[data-home-hero]");

    // 首批入库刚切进首页时，如果主视觉横图还没就绪，等主图快车道落地后顺滑补刷一次。
    if (!hero && !document.querySelector("[data-empty-library]")) {
        let heroReloaded = false;
        const onWarmHero = (event) => {
            if (heroReloaded || document.hidden || window.scrollY > 80) return;
            const panel = document.querySelector("[data-task-panel]");
            if (panel && !panel.hidden) return;
            const payload = event.detail || {};
            const images = Number(payload?.pipeline?.images || 0);
            const active = Boolean(payload?.active);
            if (images <= 0 && active) return;
            const now = Date.now();
            let lastAt = 0;
            try { lastAt = Number(sessionStorage.getItem("home-hero-reload-at") || 0); } catch {}
            if (now - lastAt < 8000) return;
            heroReloaded = true;
            try { sessionStorage.setItem("home-hero-reload-at", String(now)); } catch {}
            location.reload();
        };
        window.addEventListener("tasks:update", onWarmHero);
    }

    // -----------------------------------------------------------------------
    // 首页主视觉轮播
    // -----------------------------------------------------------------------
    let showcaseActive = false;
    let heroVisible = true;
    function syncHeroVisibility() {
        if (!hero) return;
        hero.classList.toggle("is-offscreen", !heroVisible || document.hidden || showcaseActive);
    }

    const viewport = hero?.querySelector("[data-hero-viewport]");
    const mediaLayers = hero ? [...hero.querySelectorAll("[data-hero-media]")] : [];
    if (hero && viewport && typeof window.EmblaCarousel === "function") {
        const embla = window.EmblaCarousel(viewport, { loop: true, duration: 28 }, [window.EmblaCarouselFade()]);
        const slides = embla.slideNodes();
        const dots = [...hero.querySelectorAll("[data-hero-dot]")];

        function loadSlide(index) {
            const pos = (index + slides.length) % slides.length;
            const media = mediaLayers[pos] || slides[pos];
            const image = media?.querySelector("[data-hero-url]");
            if (!image) return;
            image.src = image.dataset.heroUrl;
            delete image.dataset.heroUrl;
            image.setAttribute("data-media-image", "");
            window.bindMediaFallback?.(media);
        }

        function warmNeighbors() {
            if (document.hidden || hero.classList.contains("is-offscreen")) return;
            loadSlide(current + 1);
            loadSlide(current - 1);
        }

        // 所有主图在单一 .home-hero-stage 内不透明叠加：旧图垫底、新图淡入到 100% 后再卸载旧图，
        // 底部 --hero-fade 只在最外层裁切一次，彻底杜绝上一张画面在底部透出残留。
        let current = embla.selectedScrollSnap();
        let leaveTimer = 0;
        let fadeToken = 0;
        function clearLeaving(token = fadeToken) {
            if (token !== fadeToken) return;
            clearTimeout(leaveTimer);
            mediaLayers.forEach((layer) => layer.classList.remove("is-leaving"));
        }

        function select() {
            const index = embla.selectedScrollSnap();
            loadSlide(index);
            const changed = index !== current;
            if (changed) {
                fadeToken += 1;
                const token = fadeToken;
                clearTimeout(leaveTimer);
                mediaLayers.forEach((layer) => layer.classList.remove("is-leaving"));
                const outgoing = mediaLayers[current];
                const incoming = mediaLayers[index];
                if (outgoing) {
                    outgoing.classList.remove("is-selected");
                    outgoing.classList.add("is-leaving");
                }
                if (incoming) {
                    incoming.classList.remove("is-leaving", "is-selected");
                    void incoming.offsetWidth;
                    incoming.classList.add("is-selected");
                    if (!reduceMotion.matches) {
                        incoming.addEventListener("transitionend", (e) => {
                            if (e.target === incoming && e.propertyName === "opacity") clearLeaving(token);
                        }, { once: true });
                        leaveTimer = window.setTimeout(() => clearLeaving(token), 750);
                    } else {
                        clearLeaving(token);
                    }
                }
                current = index;
            } else {
                fadeToken += 1;
                clearTimeout(leaveTimer);
                mediaLayers.forEach((layer, position) => {
                    layer.classList.toggle("is-selected", position === index);
                    layer.classList.remove("is-leaving");
                });
            }
            slides.forEach((slide, position) => {
                const selected = position === index;
                slide.classList.toggle("is-selected", selected);
                slide.toggleAttribute("inert", !selected);
            });
            dots.forEach((dot, position) => {
                dot.classList.toggle("is-selected", position === index);
                dot.setAttribute("aria-selected", position === index ? "true" : "false");
            });
            hero.dispatchEvent(new Event("media:backdrop"));
            window.MediaEffects?.revealHeroCopy(slides[index]?.querySelector("[data-hero-copy]"));
        }

        dots.forEach((dot) => dot.addEventListener("click", () => embla.scrollTo(Number(dot.dataset.heroDot), reduceMotion.matches)));
        const prev = () => embla.scrollPrev(reduceMotion.matches);
        const next = () => embla.scrollNext(reduceMotion.matches);
        hero.querySelector("[data-hero-prev]")?.addEventListener("click", prev);
        hero.querySelector("[data-hero-next]")?.addEventListener("click", next);
        hero.addEventListener("keydown", (event) => {
            if (showcaseActive || event.target.closest("input, textarea")) return;
            if (event.key === "ArrowLeft") prev();
            if (event.key === "ArrowRight") next();
        });

        function syncProgress() {
            hero.classList.toggle("is-playing", !reduceMotion.matches);
        }
        hero.addEventListener("animationend", (event) => {
            if (!reduceMotion.matches && event.animationName === "hero-progress" && event.target.closest(".home-hero-dot.is-selected")) embla.scrollNext();
        });
        reduceMotion.addEventListener?.("change", syncProgress);
        embla.on("select", select);
        embla.on("settle", () => {
            warmNeighbors();
        });

        // 导航快照保留当前推镜位置与进度；从浏览器缓存返回时继续播放。
        let pausedAnimations = [];
        hero.addEventListener("media:navigate", () => {
            if (hero.classList.contains("is-navigating")) return;
            hero.classList.add("is-navigating");
            pausedAnimations = hero.getAnimations({ subtree: true }).filter((animation) => animation.playState === "running");
            pausedAnimations.forEach((animation) => animation.pause());
        });
        window.addEventListener("pageshow", () => {
            if (!hero.classList.contains("is-navigating")) return;
            hero.classList.remove("is-navigating");
            pausedAnimations.forEach((animation) => animation.play());
            pausedAnimations = [];
        });

        // 停在片单或窗口最小化时，冻结主图推镜与圆点倒计时。
        function syncVisibility() {
            syncHeroVisibility();
            if (document.readyState === "complete") warmNeighbors();
        }
        new IntersectionObserver(([entry]) => {
            heroVisible = entry.isIntersecting;
            syncVisibility();
        }).observe(hero);
        document.addEventListener("visibilitychange", syncVisibility);
        window.addEventListener("load", warmNeighbors, { once: true });
        hero.classList.add("is-ready");
        select();
        syncProgress();
    }

    // -----------------------------------------------------------------------
    // 全屏沉浸式海报墙（全库循环、纯展示 Logo/星级/评分、鼠标移动才浮出退出键）
    // -----------------------------------------------------------------------
    const showcase = document.querySelector("[data-cinema-showcase]");
    const openButtons = [...document.querySelectorAll("[data-showcase-open]")];
    if (!showcase || !openButtons.length) return;

    const layers = [...showcase.querySelectorAll("[data-showcase-layer]")];
    const metaEl = showcase.querySelector("[data-showcase-meta]");
    const exitBtn = showcase.querySelector("[data-showcase-exit]");
    const apiUrl = showcase.dataset.apiUrl || "/api/showcase";
    const SLIDE_INTERVAL_MS = 9500;
    const EXIT_HIDE_MS = 2400;
    const CURSOR_HIDE_MS = 1800;

    let cachedItems = null;
    let deck = [];
    let deckIndex = 0;
    let activeLayer = 0;
    let driftToggle = false;
    let slideTimer = 0;
    let metaTimer = 0;
    let exitTimer = 0;
    let idleTimer = 0;
    let sessionToken = 0;
    let hoverExit = false;
    let pointerOrigin = null;
    let openedAt = 0;
    let enteredFullscreen = false;
    let prevOverflow = "";

    function escapeHtml(value) {
        return String(value ?? "")
            .replace(/&/g, "&amp;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;")
            .replace(/"/g, "&quot;");
    }

    function shuffleDeck(items, avoidId = null) {
        const copy = items.slice();
        for (let i = copy.length - 1; i > 0; i--) {
            const j = Math.floor(Math.random() * (i + 1));
            [copy[i], copy[j]] = [copy[j], copy[i]];
        }
        if (avoidId && copy.length > 1 && copy[0].title_id === avoidId) {
            const swap = 1 + Math.floor(Math.random() * (copy.length - 1));
            [copy[0], copy[swap]] = [copy[swap], copy[0]];
        }
        return copy;
    }

    function heroFallbackItems() {
        if (!hero) return [];
        const layersList = [...hero.querySelectorAll("[data-hero-media]")];
        return [...hero.querySelectorAll(".home-hero-slide")].map((slide, idx) => {
            const img = (layersList[idx] || slide).querySelector(".home-hero-backdrop");
            const logo = slide.querySelector(".home-hero-logo");
            const title = slide.querySelector(".home-hero-title")?.textContent?.trim() || "";
            const ratingText = slide.querySelector(".home-hero-meta .text-warning")?.textContent?.trim() || "";
            const ratingVal = Number.parseFloat(ratingText);
            const stars = Number.isFinite(ratingVal) && ratingVal > 0
                ? Math.max(0.5, Math.min(5, Math.round(ratingVal) / 2))
                : null;
            return {
                title_id: `hero-${idx}`,
                title,
                backdrop_url: img?.getAttribute("src") || img?.dataset.heroUrl || "",
                logo_url: logo?.getAttribute("src") || null,
                rating: Number.isFinite(ratingVal) ? ratingVal : null,
                stars,
                ratings: [],
            };
        }).filter((item) => item.backdrop_url);
    }

    async function loadLibraryItems() {
        if (cachedItems && cachedItems.length) return cachedItems;
        try {
            const response = await fetch(apiUrl, { headers: { Accept: "application/json" } });
            if (response.ok) {
                const payload = await response.json();
                if (Array.isArray(payload.items) && payload.items.length) {
                    cachedItems = payload.items.filter((item) => item.backdrop_url);
                    return cachedItems;
                }
            }
        } catch {}
        return heroFallbackItems();
    }

    function preloadImage(url) {
        return new Promise((resolve) => {
            if (!url) { resolve(false); return; }
            const probe = new Image();
            probe.decoding = "async";
            probe.onload = () => {
                if (typeof probe.decode === "function") {
                    probe.decode().then(() => resolve(true), () => resolve(true));
                } else {
                    resolve(true);
                }
            };
            probe.onerror = () => resolve(false);
            probe.src = url;
        });
    }

    function tuneDarkLogo(img) {
        if (!img.naturalWidth || !img.naturalHeight) return;
        try {
            const w = Math.min(64, img.naturalWidth);
            const h = Math.max(1, Math.round((img.naturalHeight / img.naturalWidth) * w));
            const canvas = document.createElement("canvas");
            canvas.width = w;
            canvas.height = h;
            const ctx = canvas.getContext("2d", { willReadFrequently: true });
            ctx.drawImage(img, 0, 0, w, h);
            const data = ctx.getImageData(0, 0, w, h).data;
            let lum = 0;
            let samples = 0;
            for (let i = 0; i < data.length; i += 4) {
                if (data[i + 3] < 128) continue;
                lum += data[i] * 3 + data[i + 1] * 6 + data[i + 2];
                samples++;
            }
            if (!samples) return;
            const avg = lum / samples; // 0..2550
            if (avg < 320) img.classList.add("is-inverted");
            else if (avg < 960) img.classList.add("is-lifted");
        } catch {}
    }

    function renderStarsHtml(stars) {
        if (typeof stars !== "number" || !Number.isFinite(stars) || stars <= 0) return "";
        const uid = `sws-${sessionToken}-${deckIndex}`;
        let html = `<div class="cinema-showcase-stars" aria-label="${stars} / 5 星">`;
        for (let i = 1; i <= 5; i++) {
            const full = stars >= i;
            const half = !full && stars >= i - 0.5;
            if (full) {
                html += `<svg class="cinema-showcase-star" viewBox="0 0 24 24" aria-hidden="true"><path fill="#f5c518" d="M12 2.4l2.92 5.92 6.53.95-4.72 4.6 1.11 6.5L12 17.3l-5.84 3.07 1.11-6.5-4.72-4.6 6.53-.95z"/></svg>`;
            } else if (half) {
                const gid = `${uid}-${i}`;
                html += `<svg class="cinema-showcase-star" viewBox="0 0 24 24" aria-hidden="true"><defs><linearGradient id="${gid}"><stop offset="50%" stop-color="#f5c518"/><stop offset="50%" stop-color="rgba(255,255,255,0.24)"/></linearGradient></defs><path fill="url(#${gid})" d="M12 2.4l2.92 5.92 6.53.95-4.72 4.6 1.11 6.5L12 17.3l-5.84 3.07 1.11-6.5-4.72-4.6 6.53-.95z"/></svg>`;
            } else {
                html += `<svg class="cinema-showcase-star" viewBox="0 0 24 24" aria-hidden="true"><path fill="rgba(255,255,255,0.22)" d="M12 2.4l2.92 5.92 6.53.95-4.72 4.6 1.11 6.5L12 17.3l-5.84 3.07 1.11-6.5-4.72-4.6 6.53-.95z"/></svg>`;
            }
        }
        html += "</div>";
        return html;
    }

    function renderMeta(item, immediate = false) {
        if (!metaEl) return;
        const apply = () => {
            const logoHtml = item.logo_url
                ? `<img class="cinema-showcase-logo" src="${escapeHtml(item.logo_url)}" alt="${escapeHtml(item.title)}">`
                : `<h2 class="cinema-showcase-title">${escapeHtml(item.title)}</h2>`;
            const starsHtml = renderStarsHtml(item.stars);
            const ratingsList = Array.isArray(item.ratings) ? item.ratings : [];
            let ratingsHtml = "";
            if (ratingsList.length) {
                ratingsHtml = `<div class="cinema-showcase-ratings">` + ratingsList.map((r) => `
                    <span class="cinema-showcase-rating">
                        <img class="cinema-showcase-rating-logo cinema-showcase-rating-logo--${escapeHtml(r.key)}" src="${escapeHtml(r.icon_url || "")}" alt="${escapeHtml(r.name)}">
                        <span class="cinema-showcase-rating-score">${escapeHtml(r.score)}</span>
                    </span>`).join("") + `</div>`;
            } else if (typeof item.rating === "number" && Number.isFinite(item.rating)) {
                ratingsHtml = `<div class="cinema-showcase-ratings"><span class="cinema-showcase-rating"><span class="cinema-showcase-rating-score">${item.rating.toFixed(1)}</span></span></div>`;
            }
            const scoresHtml = (starsHtml || ratingsHtml)
                ? `<div class="cinema-showcase-scores">${starsHtml}${ratingsHtml}</div>`
                : "";
            metaEl.innerHTML = `${logoHtml}${scoresHtml}`;
            const logoImg = metaEl.querySelector(".cinema-showcase-logo");
            if (logoImg) {
                logoImg.addEventListener("load", () => tuneDarkLogo(logoImg), { once: true });
                logoImg.addEventListener("error", () => {
                    const fallback = document.createElement("h2");
                    fallback.className = "cinema-showcase-title";
                    fallback.textContent = item.title || "";
                    logoImg.replaceWith(fallback);
                }, { once: true });
                if (logoImg.complete && logoImg.naturalWidth) tuneDarkLogo(logoImg);
            }
            requestAnimationFrame(() => metaEl.classList.remove("is-swapping"));
        };

        clearTimeout(metaTimer);
        if (immediate) {
            metaEl.classList.add("is-swapping");
            apply();
        } else {
            metaEl.classList.add("is-swapping");
            metaTimer = window.setTimeout(apply, 320);
        }
    }

    function nextItem() {
        if (!deck.length) return null;
        if (deckIndex >= deck.length) {
            const lastId = deck[deck.length - 1]?.title_id || null;
            deck = shuffleDeck(deck, lastId);
            deckIndex = 0;
        }
        return deck[deckIndex++];
    }

    function peekNextItem() {
        if (!deck.length) return null;
        return deck[deckIndex < deck.length ? deckIndex : 0];
    }

    function scheduleNext(token) {
        clearTimeout(slideTimer);
        if (deck.length <= 1 || !showcaseActive || token !== sessionToken || document.hidden) return;
        const upcoming = peekNextItem();
        if (upcoming?.backdrop_url) preloadImage(upcoming.backdrop_url);
        slideTimer = window.setTimeout(() => advance(token), SLIDE_INTERVAL_MS);
    }

    async function showSlide(item, token, immediate = false) {
        if (!item || !showcaseActive || token !== sessionToken) return;
        await preloadImage(item.backdrop_url);
        if (!showcaseActive || token !== sessionToken) return;

        const incomingIdx = immediate ? 0 : (activeLayer === 0 ? 1 : 0);
        const outgoingIdx = incomingIdx === 0 ? 1 : 0;
        const incoming = layers[incomingIdx];
        const outgoing = layers[outgoingIdx];
        const incomingImg = incoming.querySelector("img");

        driftToggle = !driftToggle;
        const driftClass = driftToggle ? "is-drift-a" : "is-drift-b";

        // 重置进场层并触发新推镜动画，同时让退场层不透明垫底直至溶解结束。
        incoming.classList.remove("is-active", "is-leaving", "is-drift-a", "is-drift-b");
        incomingImg.src = item.backdrop_url;
        if (!immediate && outgoing.classList.contains("is-active")) {
            outgoing.classList.remove("is-active");
            outgoing.classList.add("is-leaving");
        }
        void incoming.offsetWidth;
        incoming.classList.add(driftClass);
        requestAnimationFrame(() => {
            if (!showcaseActive || token !== sessionToken) return;
            incoming.classList.add("is-active");
        });
        activeLayer = incomingIdx;
        renderMeta(item, immediate);
        scheduleNext(token);
    }

    async function advance(token) {
        if (!showcaseActive || token !== sessionToken) return;
        const item = nextItem();
        if (!item) return;
        await showSlide(item, token, false);
    }

    function scheduleCursorIdle() {
        clearTimeout(idleTimer);
        idleTimer = window.setTimeout(() => {
            if (showcaseActive && !hoverExit) showcase.classList.add("is-idle");
        }, CURSOR_HIDE_MS);
    }

    function revealExit() {
        if (!showcaseActive) return;
        showcase.classList.remove("is-idle");
        showcase.classList.add("has-exit");
        clearTimeout(exitTimer);
        clearTimeout(idleTimer);
        if (hoverExit) return;
        exitTimer = window.setTimeout(() => {
            if (!showcaseActive || hoverExit) return;
            showcase.classList.remove("has-exit");
            showcase.classList.add("is-idle");
        }, EXIT_HIDE_MS);
    }

    function onPointerMove(event) {
        if (!showcaseActive) return;
        // 忽略刚进入全屏 250ms 内的浏览器合成定位事件，以及小于 4px 的微小抖动。
        if (performance.now() - openedAt < 250) {
            pointerOrigin = { x: event.clientX, y: event.clientY };
            return;
        }
        if (!pointerOrigin) {
            pointerOrigin = { x: event.clientX, y: event.clientY };
            return;
        }
        const dx = event.clientX - pointerOrigin.x;
        const dy = event.clientY - pointerOrigin.y;
        if (dx * dx + dy * dy < 16) return;
        pointerOrigin = { x: event.clientX, y: event.clientY };
        revealExit();
    }

    function onTouchStart(event) {
        if (!showcaseActive) return;
        if (event.target.closest("[data-showcase-exit]")) return;
        if (showcase.classList.contains("has-exit")) {
            clearTimeout(exitTimer);
            showcase.classList.remove("has-exit");
        } else {
            revealExit();
        }
    }

    function onKeyDown(event) {
        if (!showcaseActive) return;
        if (event.key === "Escape") {
            event.preventDefault();
            closeShowcase();
            return;
        }
        revealExit();
    }

    function onFullscreenChange() {
        if (showcaseActive && enteredFullscreen && !document.fullscreenElement) {
            closeShowcase(false);
        }
    }

    function onShowcaseVisibility() {
        if (!showcaseActive) return;
        if (document.hidden) {
            clearTimeout(slideTimer);
        } else {
            scheduleNext(sessionToken);
        }
    }

    async function openShowcase() {
        if (showcaseActive) return;
        showcaseActive = true;
        sessionToken += 1;
        const token = sessionToken;
        openedAt = performance.now();
        pointerOrigin = null;
        hoverExit = false;
        enteredFullscreen = false;

        prevOverflow = document.documentElement.style.overflow;
        document.documentElement.style.overflow = "hidden";
        syncHeroVisibility();

        layers.forEach((layer) => layer.classList.remove("is-active", "is-leaving", "is-drift-a", "is-drift-b"));
        showcase.classList.remove("has-exit", "is-idle", "is-open");
        showcase.hidden = false;
        requestAnimationFrame(() => showcase.classList.add("is-open"));
        scheduleCursorIdle();

        window.addEventListener("pointermove", onPointerMove, { passive: true });
        showcase.addEventListener("touchstart", onTouchStart, { passive: true });
        window.addEventListener("keydown", onKeyDown);
        document.addEventListener("fullscreenchange", onFullscreenChange);
        document.addEventListener("visibilitychange", onShowcaseVisibility);

        if (typeof showcase.requestFullscreen === "function" && !document.fullscreenElement) {
            try {
                await showcase.requestFullscreen();
                if (showcaseActive && token === sessionToken) enteredFullscreen = true;
            } catch {}
        }

        const items = await loadLibraryItems();
        if (!showcaseActive || token !== sessionToken) return;
        if (!items.length) {
            closeShowcase();
            return;
        }
        deck = shuffleDeck(items);
        deckIndex = 0;
        const first = nextItem();
        await showSlide(first, token, true);
    }

    function closeShowcase(exitFs = true) {
        if (!showcaseActive) return;
        showcaseActive = false;
        sessionToken += 1;
        clearTimeout(slideTimer);
        clearTimeout(metaTimer);
        clearTimeout(exitTimer);
        clearTimeout(idleTimer);

        window.removeEventListener("pointermove", onPointerMove);
        showcase.removeEventListener("touchstart", onTouchStart);
        window.removeEventListener("keydown", onKeyDown);
        document.removeEventListener("fullscreenchange", onFullscreenChange);
        document.removeEventListener("visibilitychange", onShowcaseVisibility);

        showcase.classList.remove("is-open", "has-exit", "is-idle");
        document.documentElement.style.overflow = prevOverflow;
        syncHeroVisibility();

        if (exitFs && document.fullscreenElement === showcase) {
            document.exitFullscreen?.().catch(() => {});
        }
        window.setTimeout(() => {
            if (!showcaseActive) {
                showcase.hidden = true;
                layers.forEach((layer) => layer.classList.remove("is-active", "is-leaving", "is-drift-a", "is-drift-b"));
            }
        }, 420);
    }

    openButtons.forEach((btn) => btn.addEventListener("click", openShowcase));
    exitBtn?.addEventListener("click", () => closeShowcase());
    exitBtn?.addEventListener("pointerenter", () => {
        hoverExit = true;
        clearTimeout(exitTimer);
        clearTimeout(idleTimer);
    });
    exitBtn?.addEventListener("pointerleave", () => {
        hoverExit = false;
        if (showcaseActive) revealExit();
    });
})();
