// 首页主视觉：Embla 淡入淡出轮播、自动播放（悬停暂停）、圆点导航，以及全屏沉浸式海报墙。
(() => {
    // 仅首次建库时等待第一部作品。消费标记后再刷新，避免历史任务触发循环刷新。
    let pending;
    try {
        pending = sessionStorage.getItem("onboard-import");
        sessionStorage.removeItem("onboard-import");
    } catch {}
    if (pending && document.querySelector("[data-empty-library]")) {
        const showFirstTitle = tasks => {
            if (tasks.some(task => task.kind === "import" && task.core > 0 && (task.poster || !window.TaskCenter.active(task)))) {
                location.reload();
            }
        };
        window.addEventListener("tasks:update", event => showFirstTitle(event.detail.tasks));
        // 首次轮询可能比 defer 脚本更早完成。
        try { showFirstTitle(JSON.parse(sessionStorage.getItem("tasks-state"))?.tasks || []); } catch {}
    }

    const hero = document.querySelector("[data-home-hero]");
    const reduceMotion = window.matchMedia("(prefers-reduced-motion: reduce)");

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
