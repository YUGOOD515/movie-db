// 首页主视觉：空库导览台、Embla 淡入淡出轮播、自动播放（悬停暂停）、圆点导航，以及全屏沉浸式海报墙。
(() => {
    const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)");

    // 消费首次引导遗留标记，不再自动刷新页面，由空库导览台状态条承接并交由用户点击「进入媒体库」。
    try { sessionStorage.removeItem("onboard-import"); } catch {}

    // -----------------------------------------------------------------------
    // 空库首页：建库进度与新手导览台
    // -----------------------------------------------------------------------
    const guide = document.querySelector("[data-empty-guide]");
    if (guide) {
        const SVG_NS = "http://www.w3.org/2000/svg";
        const VW = 1280;
        const VH = 720;
        const FOCUS_CONFIG = [
            // 图 1：侧边栏（主题切换为主焦点）
            [
                { x: 0.1773, y: 0.9042, w: 0.0281, h: 0.05, shape: "circle", label: "深浅主题", tagPos: "right" },
            ],
            // 图 2：AI 导入助手面板
            [
                { x: 0.0516, y: 0.0944, w: 0.30, h: 0.488, shape: "rect", rx: 22, label: "AI 导入助手", tagPos: "right-top" },
            ],
            // 图 3：个性化换图操作区
            [
                { x: 0.0641, y: 0.3178, w: 0.2781, h: 0.1977, shape: "rect", rx: 14, label: "更换海报与背景", tagPos: "bottom" },
                { x: 0.2744, y: 0.2467, w: 0.0678, h: 0.0411, shape: "rect", rx: 10, label: "更多图片", tagPos: "right" },
            ],
        ];
        const TIP_BODIES = [
            "点左上角打开侧边栏，切换页面，也能切换深浅主题。",
            "点左上角圆钮查看进度、更新网盘，认错的影片也在这里改。",
            "更换海报和背景图，在首页还能打开全屏海报墙。",
        ];

        const statusBox = guide.querySelector("[data-guide-status]");
        const iconBox = guide.querySelector("[data-guide-icon]");
        const titleEl = guide.querySelector("[data-guide-title]");
        const descEl = guide.querySelector("[data-guide-desc]");
        const actionsEl = guide.querySelector("[data-guide-actions]");
        const progressWrap = guide.querySelector("[data-guide-progress]");
        const progressBar = guide.querySelector("[data-guide-progress-bar]");
        const liveEl = guide.querySelector("[data-guide-live]");

        const stage = guide.querySelector("[data-guide-stage]");
        const slides = [...guide.querySelectorAll("[data-guide-slide]")];
        const focusLayer = guide.querySelector("[data-guide-focus]");
        const prevBtn = guide.querySelector("[data-guide-prev]");
        const nextBtn = guide.querySelector("[data-guide-next]");
        const tabs = [...guide.querySelectorAll("[data-guide-tab]")];
        const mobileBody = guide.querySelector("[data-guide-mobile-body]");

        const emptyKind = guide.dataset.emptyKind || "no_drive";
        const sourcesUrl = guide.dataset.sourcesUrl || "/settings#sources";
        const discoverUrl = guide.dataset.discoverUrl || "/discover";
        const tasksUrl = guide.dataset.tasksUrl || "/manager/tasks";

        let currentIndex = 0;
        let focusTimer = 0;
        let maxTitles = 0;
        let lastPhaseKey = "";
        let lastActionSig = "";
        let receivedTasks = false;

        function svgEl(tag, attrs = {}) {
            const node = document.createElementNS(SVG_NS, tag);
            for (const [key, val] of Object.entries(attrs)) {
                node.setAttribute(key, String(val));
            }
            return node;
        }

        function iconHtml(name) {
            return window.appIcon ? window.appIcon(name, "") : "";
        }

        function openAssistant(event) {
            event.preventDefault();
            event.stopPropagation();
            const orb = document.querySelector("[data-task-orb]");
            if (orb) orb.click();
        }

        function buildFocus(index) {
            if (!focusLayer) return;
            const items = FOCUS_CONFIG[index] || [];
            focusLayer.innerHTML = "";
            if (!items.length) return;

            const maskId = `guide-focus-mask-${index}-${Date.now()}`;
            const svg = svgEl("svg", {
                class: "empty-guide-focus-svg",
                viewBox: `0 0 ${VW} ${VH}`,
                preserveAspectRatio: "none",
            });
            const defs = svgEl("defs");
            const mask = svgEl("mask", { id: maskId });
            mask.append(svgEl("rect", { x: 0, y: 0, width: VW, height: VH, fill: "#ffffff" }));

            const rings = [];
            const tags = [];
            const pad = 6;

            items.forEach((item, idx) => {
                const isPrimary = idx === 0;
                const x = item.x * VW;
                const y = item.y * VH;
                const w = item.w * VW;
                const h = item.h * VH;

                if (item.shape === "circle") {
                    const cx = x + w / 2;
                    const cy = y + h / 2;
                    const r = Math.max(w, h) / 2;
                    mask.append(svgEl("circle", { cx, cy, r, fill: "#000000" }));
                    const ringR = r + pad;
                    rings.push(svgEl("circle", {
                        cx, cy, r: ringR,
                        fill: "none",
                        stroke: "#ffffff",
                        "stroke-width": "1.5",
                        "vector-effect": "non-scaling-stroke",
                        class: isPrimary ? "empty-guide-ring" : "empty-guide-ring empty-guide-ring--secondary",
                    }));
                    if (isPrimary) {
                        rings.push(svgEl("circle", {
                            cx, cy, r: ringR,
                            fill: "none",
                            stroke: "#ffffff",
                            "stroke-width": "1.5",
                            "vector-effect": "non-scaling-stroke",
                            class: "empty-guide-pulse",
                        }));
                    }
                    tags.push({ item, left: cx + ringR + 8, top: cy - 12, box: { x: cx - ringR, y: cy - ringR, w: ringR * 2, h: ringR * 2 } });
                } else {
                    const rx = item.rx ?? 14;
                    mask.append(svgEl("rect", { x, y, width: w, height: h, rx, ry: rx, fill: "#000000" }));
                    const rxOut = rx + pad;
                    const boxAttrs = {
                        x: x - pad, y: y - pad, width: w + pad * 2, height: h + pad * 2,
                        rx: rxOut, ry: rxOut,
                        fill: "none",
                        stroke: "#ffffff",
                        "stroke-width": "1.5",
                        "vector-effect": "non-scaling-stroke",
                    };
                    rings.push(svgEl("rect", {
                        ...boxAttrs,
                        class: isPrimary ? "empty-guide-ring" : "empty-guide-ring empty-guide-ring--secondary",
                    }));
                    if (isPrimary) {
                        rings.push(svgEl("rect", { ...boxAttrs, class: "empty-guide-pulse" }));
                    }
                    tags.push({ item, box: { x: x - pad, y: y - pad, w: w + pad * 2, h: h + pad * 2 } });
                }
            });

            defs.append(mask);
            svg.append(defs);
            svg.append(svgEl("rect", {
                x: 0, y: 0, width: VW, height: VH,
                fill: "rgba(0,0,0,0.36)",
                mask: `url(#${maskId})`,
                class: "empty-guide-dim",
            }));
            rings.forEach((r) => svg.append(r));
            focusLayer.append(svg);

            tags.forEach(({ item, box }) => {
                if (!item.label) return;
                const tag = document.createElement("span");
                tag.className = "empty-guide-tag";
                tag.textContent = item.label;
                const pos = item.tagPos || "right";
                let px = box.x + box.w + 8;
                let py = box.y + box.h / 2 - 12;
                if (pos === "right-top") {
                    px = box.x + box.w + 8;
                    py = box.y + 8;
                } else if (pos === "bottom") {
                    px = box.x + 4;
                    py = box.y + box.h + 8;
                } else if (pos === "top") {
                    px = box.x + 4;
                    py = box.y - 32;
                }
                tag.style.left = `${(Math.min(VW - 120, Math.max(8, px)) / VW) * 100}%`;
                tag.style.top = `${(Math.min(VH - 32, Math.max(8, py)) / VH) * 100}%`;
                focusLayer.append(tag);
            });
        }

        function ensureLoaded(index) {
            const img = slides[index]?.querySelector("img[data-src]");
            if (img) {
                img.src = img.dataset.src;
                img.removeAttribute("data-src");
            }
        }

        function selectTip(nextIndex, { focusTab = false } = {}) {
            const bounded = Math.max(0, Math.min(slides.length - 1, nextIndex));
            if (bounded === currentIndex) {
                if (focusTab) tabs[bounded]?.focus();
                return;
            }
            const dir = bounded > currentIndex ? 1 : -1;
            const prevIndex = currentIndex;
            currentIndex = bounded;

            ensureLoaded(bounded);
            clearTimeout(focusTimer);

            tabs.forEach((tab, idx) => {
                const selected = idx === bounded;
                tab.classList.toggle("is-selected", selected);
                tab.setAttribute("aria-selected", selected ? "true" : "false");
                tab.setAttribute("tabindex", selected ? "0" : "-1");
            });
            if (focusTab) tabs[bounded]?.focus();
            stage?.setAttribute("aria-labelledby", `guide-tab-${bounded}`);
            if (mobileBody) mobileBody.textContent = TIP_BODIES[bounded] || "";
            if (prevBtn) prevBtn.hidden = bounded === 0;
            if (nextBtn) nextBtn.hidden = bounded === slides.length - 1;

            const outgoing = slides[prevIndex];
            const incoming = slides[bounded];
            if (reduceMotion.matches) {
                outgoing?.classList.remove("is-active", "is-entering-next", "is-entering-prev");
                incoming?.classList.remove("is-entering-next", "is-entering-prev");
                incoming?.classList.add("is-active");
                focusLayer?.classList.remove("is-fading");
                buildFocus(bounded);
                return;
            }

            focusLayer?.classList.add("is-fading");
            incoming?.classList.remove("is-active", "is-entering-next", "is-entering-prev");
            incoming?.classList.add(dir > 0 ? "is-entering-next" : "is-entering-prev");
            void incoming?.offsetWidth;
            outgoing?.classList.remove("is-active");
            incoming?.classList.remove("is-entering-next", "is-entering-prev");
            incoming?.classList.add("is-active");

            focusTimer = window.setTimeout(() => {
                focusLayer?.classList.remove("is-fading");
                buildFocus(bounded);
            }, 140);
        }

        tabs.forEach((tab, idx) => {
            tab.addEventListener("click", () => selectTip(idx));
            tab.addEventListener("keydown", (event) => {
                if (event.key === "ArrowRight") { event.preventDefault(); selectTip(idx + 1, { focusTab: true }); }
                else if (event.key === "ArrowLeft") { event.preventDefault(); selectTip(idx - 1, { focusTab: true }); }
                else if (event.key === "Home") { event.preventDefault(); selectTip(0, { focusTab: true }); }
                else if (event.key === "End") { event.preventDefault(); selectTip(slides.length - 1, { focusTab: true }); }
            });
        });
        prevBtn?.addEventListener("click", () => selectTip(currentIndex - 1));
        nextBtn?.addEventListener("click", () => selectTip(currentIndex + 1));

        // 触屏左右滑动切换截图（首尾不循环）
        let touchStartX = 0;
        let touchStartY = 0;
        stage?.addEventListener("touchstart", (event) => {
            if (event.touches.length !== 1) return;
            touchStartX = event.touches[0].clientX;
            touchStartY = event.touches[0].clientY;
        }, { passive: true });
        stage?.addEventListener("touchend", (event) => {
            if (!event.changedTouches.length) return;
            const dx = event.changedTouches[0].clientX - touchStartX;
            const dy = event.changedTouches[0].clientY - touchStartY;
            if (Math.abs(dx) > 40 && Math.abs(dx) > Math.abs(dy) * 1.2) {
                selectTip(dx < 0 ? currentIndex + 1 : currentIndex - 1);
            }
        }, { passive: true });

        // 首次渲染焦点 + 空闲时预载另两张图
        buildFocus(0);
        const warmSlides = () => { ensureLoaded(1); ensureLoaded(2); };
        if ("requestIdleCallback" in window) window.requestIdleCallback(warmSlides, { timeout: 1800 });
        else window.setTimeout(warmSlides, 700);

        // ---- 状态条状态机：C(已入库) > B(待确认) > A(进行中) > D(未开始/空) ----
        function renderButtons(buttons) {
            const sig = buttons.map((b) => `${b.key}:${b.label}`).join("|");
            if (sig === lastActionSig) return;
            lastActionSig = sig;
            actionsEl.replaceChildren();
            for (const cfg of buttons) {
                const node = cfg.href ? document.createElement("a") : document.createElement("button");
                if (cfg.href) {
                    node.href = cfg.href;
                } else {
                    node.type = "button";
                    node.addEventListener("click", cfg.onClick);
                }
                node.className = cfg.primary
                    ? "btn btn-sm media-primary-action is-compact"
                    : "btn btn-sm chip-btn";
                node.textContent = cfg.label;
                actionsEl.append(node);
            }
        }

        function setIcon(kind) {
            if (iconBox.dataset.kind === kind) return;
            iconBox.dataset.kind = kind;
            if (kind === "spinner") {
                const spin = document.createElement("span");
                spin.className = "empty-guide-spinner";
                iconBox.replaceChildren(spin);
            } else if (window.appIcon) {
                const node = window.appIcon(kind, "");
                if (node instanceof Node) iconBox.replaceChildren(node);
                else iconBox.innerHTML = String(node || "");
            } else {
                iconBox.replaceChildren();
            }
        }

        function activeTask(task) {
            return task && (task.state === "running" || task.state === "queued" || task.state === "waiting");
        }

        function applyTaskState(payload) {
            receivedTasks = true;
            const tasks = Array.isArray(payload?.tasks) ? payload.tasks : [];
            const pipeline = payload?.pipeline || null;
            const pendingIssues = Number(payload?.pending_issues || 0);
            const hasActive = Boolean(payload?.active) || tasks.some(activeTask);
            const importCount = tasks.reduce((acc, task) => acc + (task.kind === "import" ? Number(task.core || 0) : 0), 0);
            const currentTitles = Math.max(Number(pipeline?.titles || 0), importCount);
            if (currentTitles > maxTitles) maxTitles = currentTitles;

            let phaseKey = "";
            let title = "";
            let desc = "";
            let icon = "spinner";
            let isWarning = false;
            let progressRatio = null;
            let buttons = [];

            if (maxTitles > 0) {
                // C：已入库（优先级最高）
                phaseKey = "C";
                icon = "circle-check";
                title = `已有 ${maxTitles} 部作品入库`;
                const hasImportRunning = tasks.some((t) => t.kind === "import" && activeTask(t) && !t.core);
                const imagesDone = Number(pipeline?.images || 0);
                const imagesTotal = Number(pipeline?.planned || 0);
                if (hasImportRunning || (pipeline && Number(pipeline.file_total || 0) > Number(pipeline.files || 0))) {
                    desc = "仍在导入，可以先进去看看";
                } else if (hasActive && imagesTotal > 0 && imagesDone < imagesTotal) {
                    desc = `正在补充海报与剧照 · ${imagesDone} / ${imagesTotal}`;
                } else if (hasActive) {
                    desc = "仍在导入，可以先进去看看";
                } else {
                    desc = "海报和资料已准备好";
                }
                buttons.push({
                    key: "enter",
                    label: "进入媒体库",
                    primary: true,
                    onClick: () => location.reload(),
                });
                if (pendingIssues > 0) {
                    buttons.push({
                        key: "issues",
                        label: `${pendingIssues} 项待确认`,
                        primary: false,
                        onClick: openAssistant,
                    });
                } else if (hasActive) {
                    buttons.push({
                        key: "progress",
                        label: "查看进度",
                        primary: false,
                        onClick: openAssistant,
                    });
                }
            } else if (pendingIssues > 0) {
                // B：待确认
                phaseKey = "B";
                icon = "triangle-alert";
                isWarning = true;
                title = `有 ${pendingIssues} 项需要你确认`;
                desc = "其余影片会继续导入";
                buttons.push({
                    key: "confirm",
                    label: "去确认",
                    primary: true,
                    onClick: openAssistant,
                });
            } else if (hasActive) {
                // A：进行中
                phaseKey = "A";
                icon = "spinner";
                title = "正在建立媒体库";
                const files = Number(pipeline?.files || 0);
                const fileTotal = Number(pipeline?.file_total || 0);
                const recognized = Number(pipeline?.recognized || 0);
                const toRecognize = Number(pipeline?.to_recognize || 0);
                const scanned = Number(pipeline?.scanned || 0);
                const scanTotal = Number(pipeline?.total || 0);
                const scanTask = tasks.find((t) => t.kind === "scan" && activeTask(t));

                if (fileTotal > 0) {
                    desc = `正在导入 · ${files} / ${fileTotal} 个视频`;
                    progressRatio = Math.min(1, files / fileTotal);
                } else if (toRecognize > 0) {
                    desc = `正在识别 · ${recognized} / ${toRecognize}`;
                    progressRatio = Math.min(1, recognized / toRecognize);
                } else if (scanned > 0) {
                    desc = `正在扫描 · 已发现 ${scanned} 项`;
                    if (scanTotal > 0) progressRatio = Math.min(1, scanned / scanTotal);
                } else if (scanTask && Number(scanTask.done || 0) > 0) {
                    desc = `正在扫描 · 已发现 ${scanTask.done} 项`;
                    if (Number(scanTask.total || 0) > 0) progressRatio = Math.min(1, scanTask.done / scanTask.total);
                } else {
                    desc = "正在扫描网盘目录…";
                }
                buttons.push({
                    key: "progress",
                    label: "查看进度",
                    primary: false,
                    onClick: openAssistant,
                });
            } else if (emptyKind === "no_drive") {
                // D1：未连网盘
                phaseKey = "D1";
                icon = "hard-drive";
                title = "连接网盘，开始建库";
                desc = "选好影视目录后会自动识别并导入";
                buttons = [
                    { key: "sources", label: "前往片源与网盘", primary: true, href: sourcesUrl },
                    { key: "discover", label: "先去发现页逛逛", primary: false, href: discoverUrl },
                ];
            } else if (emptyKind === "no_root") {
                // D2：未选目录
                phaseKey = "D2";
                icon = "folder";
                title = "还没选择影视目录";
                desc = "选好后会自动开始扫描";
                buttons = [
                    { key: "sources", label: "前往片源与网盘", primary: true, href: sourcesUrl },
                    { key: "discover", label: "先去发现页逛逛", primary: false, href: discoverUrl },
                ];
            } else {
                // D3：扫描后仍空
                phaseKey = "D3";
                icon = "folder-search";
                title = "没有找到可导入的影片";
                desc = "检查所选目录，或换一个目录再试";
                buttons = [
                    { key: "sources", label: "前往片源与网盘", primary: true, href: sourcesUrl },
                    { key: "discover", label: "先去发现页逛逛", primary: false, href: discoverUrl },
                ];
            }

            statusBox.classList.toggle("is-warning", isWarning);
            setIcon(icon);
            titleEl.textContent = title;
            descEl.textContent = desc;
            renderButtons(buttons);

            if (phaseKey === "A" && progressRatio !== null) {
                progressWrap.hidden = false;
                progressBar.style.transform = `scaleX(${Math.max(0.03, progressRatio)})`;
            } else {
                progressWrap.hidden = true;
            }

            if (phaseKey !== lastPhaseKey) {
                lastPhaseKey = phaseKey;
                if (liveEl) liveEl.textContent = title;
            }
        }

        window.addEventListener("tasks:update", (event) => applyTaskState(event.detail));

        // 首屏补读 sessionStorage 缓存；若无则主动拉取一次避免长时间停留“正在读取建库状态”
        try {
            const cached = JSON.parse(sessionStorage.getItem("tasks-state") || "null");
            if (cached && typeof cached === "object") applyTaskState(cached);
        } catch {}
        window.setTimeout(() => {
            if (receivedTasks) return;
            fetch(tasksUrl, { headers: { Accept: "application/json" } })
                .then((res) => (res.ok ? res.json() : null))
                .then((data) => { if (!receivedTasks && data) applyTaskState(data); })
                .catch(() => { if (!receivedTasks) applyTaskState({}); });
        }, 450);
    }

    const hero = document.querySelector("[data-home-hero]");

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
