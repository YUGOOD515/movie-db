// 影院化视觉效果（全站）：BlurHash 占位、海报倾斜、入场动画与跨页面转场。
// 均为渐进增强：脚本或第三方库加载失败时，页面保持原有显示。
import { decode } from "./vendor/blurhash.mjs";

const root = document.documentElement;
const reduceMotionQuery = window.matchMedia("(prefers-reduced-motion: reduce)");
const finePointerQuery = window.matchMedia("(hover: hover) and (pointer: fine)");
const isReduced = () => reduceMotionQuery.matches;
const isFinePointer = () => finePointerQuery.matches;
const { animate, inView, stagger } = window.Motion || {};
const EASE = [0.16, 1, 0.3, 1];

// ---------------------------------------------------------------------------
// BlurHash：图片加载完成前显示模糊色块，加载后淡入
// ---------------------------------------------------------------------------
const placeholderCache = new Map();

function placeholderUrl(hash, ratio) {
    const width = 32;
    const height = Math.max(8, Math.min(64, Math.round(width * ratio)));
    const key = `${hash}:${height}`;
    if (!placeholderCache.has(key)) {
        const canvas = document.createElement("canvas");
        canvas.width = width;
        canvas.height = height;
        canvas.getContext("2d").putImageData(new ImageData(decode(hash, width, height), width, height), 0, 0);
        placeholderCache.set(key, canvas.toDataURL());
    }
    return placeholderCache.get(key);
}

function bindPlaceholders(scope = document) {
    scope.querySelectorAll("[data-blurhash]:not([data-blurhash-bound])").forEach((element) => {
        element.setAttribute("data-blurhash-bound", "");
        const image = element.querySelector("img.media-cover");
        if (!image || (image.complete && image.naturalWidth)) {
            return;
        }
        try {
            const ratio = element.clientWidth ? element.clientHeight / element.clientWidth : 0.5625;
            element.style.backgroundImage = `url(${placeholderUrl(element.dataset.blurhash, ratio || 0.5625)})`;
        } catch {
            return;
        }
        element.classList.add("has-placeholder");
        const done = () => element.classList.add("is-loaded");
        image.addEventListener("load", done, { once: true });
        image.addEventListener("error", done, { once: true });
        if (image.complete) {
            done();
        }
    });
}

// ---------------------------------------------------------------------------
// 海报悬停倾斜（vanilla-tilt），仅桌面精确指针；保留 7° 倾角与原有反光缩放，
// 优化快速划过时的切换与失焦 / 滚动后的即时复位。
// ---------------------------------------------------------------------------
let activeTiltCard = null;
let tiltGuardsBound = false;
let tiltScrollFrame = 0;
const tiltCleanupTimers = new WeakMap();
const tiltListenersBound = new WeakSet();

function resetTiltCard(card, immediate = false) {
    if (!card) {
        return;
    }
    clearTimeout(tiltCleanupTimers.get(card));
    tiltCleanupTimers.delete(card);
    card.vanillaTilt?.reset();
    if (immediate) {
        card.style.transition = "none";
        card.style.transform = "";
        card.style.willChange = "";
        const glare = card.querySelector(".js-tilt-glare-inner");
        if (glare) {
            glare.style.transition = "none";
            glare.style.opacity = "0";
        }
    } else {
        tiltCleanupTimers.set(card, window.setTimeout(() => {
            tiltCleanupTimers.delete(card);
            if (activeTiltCard !== card) {
                card.style.willChange = "";
            }
        }, 280));
    }
    if (activeTiltCard === card) {
        activeTiltCard = null;
    }
}

function resetActiveTilt(immediate = false) {
    if (activeTiltCard) {
        resetTiltCard(activeTiltCard, immediate);
    }
}

function bindTiltGuards() {
    if (tiltGuardsBound) {
        return;
    }
    tiltGuardsBound = true;
    const onScroll = () => {
        if (!activeTiltCard || tiltScrollFrame) {
            return;
        }
        tiltScrollFrame = requestAnimationFrame(() => {
            tiltScrollFrame = 0;
            resetActiveTilt();
        });
    };
    window.addEventListener("scroll", onScroll, { passive: true, capture: true });
    window.addEventListener("blur", () => resetActiveTilt());
    window.addEventListener("pagehide", () => resetActiveTilt(true));
    document.addEventListener("visibilitychange", () => {
        if (document.hidden) {
            resetActiveTilt(true);
        }
    });
}

function destroyAllTilt() {
    resetActiveTilt(true);
    document.querySelectorAll("[data-tilt-bound]").forEach((card) => {
        card.vanillaTilt?.destroy();
        card.querySelectorAll(".js-tilt-glare").forEach((glare) => glare.remove());
        card.removeAttribute("data-tilt-bound");
        card.style.transform = "";
        card.style.transition = "";
        card.style.willChange = "";
    });
}

function bindTilt(scope = document) {
    if (!isFinePointer() || isReduced() || !window.VanillaTilt) {
        return;
    }
    const cards = [...scope.querySelectorAll("[data-tilt-card]:not([data-tilt-bound])")];
    if (!cards.length) {
        return;
    }
    bindTiltGuards();
    cards.forEach((card) => {
        card.setAttribute("data-tilt-bound", "");
        if (tiltListenersBound.has(card)) {
            return;
        }
        tiltListenersBound.add(card);
        card.addEventListener("pointerenter", (event) => {
            if (!card.hasAttribute("data-tilt-bound")) {
                return;
            }
            if (event.pointerType && event.pointerType !== "mouse") {
                resetTiltCard(card, true);
                return;
            }
            if (activeTiltCard && activeTiltCard !== card) {
                resetTiltCard(activeTiltCard);
            }
            activeTiltCard = card;
        }, { passive: true });
        card.addEventListener("pointerleave", () => {
            if (!card.hasAttribute("data-tilt-bound")) {
                return;
            }
            resetTiltCard(card);
        }, { passive: true });
        card.addEventListener("pointercancel", () => {
            if (!card.hasAttribute("data-tilt-bound")) {
                return;
            }
            resetTiltCard(card, true);
        }, { passive: true });
    });
    window.VanillaTilt.init(cards, {
        max: 7,
        speed: 260,
        scale: 1.035,
        perspective: 900,
        glare: true,
        "max-glare": 0.22,
        gyroscope: false,
    });
}

// ---------------------------------------------------------------------------
// 入场动画（Motion）：仅首访触发，总时长约 300ms，不隐藏剩余卡片；
// 快滚或前进 / 后退返回时跳过动画、保持静止。
// ---------------------------------------------------------------------------
const REVEAL_LIMIT = 6;
let fastScrolling = false;
let lastScrollY = window.scrollY;
let lastScrollAt = performance.now();
let fastScrollResetTimer = 0;

function revealAllInstantly() {
    root.classList.remove("motion-reveal");
    document.querySelectorAll(".library-section:not(.is-revealed)").forEach((section) => {
        section.classList.add("is-revealed");
    });
}

function revealSection(section, { instant = false } = {}) {
    if (section.classList.contains("is-revealed")) {
        return;
    }
    section.classList.add("is-revealed");
    if (instant || fastScrolling || isReduced() || !animate) {
        return;
    }
    const rect = section.getBoundingClientRect();
    // 已经滚出视口上方或距离视口很远的区块不再补播入场
    if (rect.bottom < 0 || rect.top > window.innerHeight * 1.05) {
        return;
    }
    const header = section.querySelector(":scope > header");
    if (header) {
        animate(
            header,
            { opacity: [0, 1], transform: ["translateY(8px)", "none"] },
            { duration: 0.22, ease: EASE },
        );
    }
    const items = [...section.querySelectorAll(".media-rail-item")].slice(0, REVEAL_LIMIT);
    if (items.length) {
        // 仅前 6 张错开入场（10ms + 5*18ms + 220ms ≈ 320ms），剩余卡片随 is-revealed 立即可见。
        animate(
            items,
            { opacity: [0, 1], transform: ["translateY(10px)", "none"] },
            { duration: 0.22, ease: EASE, delay: stagger(0.018, { startDelay: 0.01 }) },
        );
    }
}

function sweepVisibleSections(instant = false) {
    document.querySelectorAll(".library-section:not(.is-revealed)").forEach((section) => {
        const rect = section.getBoundingClientRect();
        if (rect.top < window.innerHeight * 1.05) {
            revealSection(section, { instant: instant || rect.bottom < 40 });
        }
    });
}

function bindReveal() {
    if (!root.classList.contains("motion-reveal")) {
        return;
    }
    const navType = performance.getEntriesByType?.("navigation")?.[0]?.type;
    if (!animate || !inView || isReduced() || navType === "back_forward" || window.scrollY > 120) {
        revealAllInstantly();
        return;
    }

    inView(".library-section", (section) => revealSection(section), { amount: 0.05 });
    // 首屏立即可见的区块立刻开始，不额外等观察器回调。
    sweepVisibleSections(false);

    let scrollSweepFrame = 0;
    const onScroll = () => {
        const now = performance.now();
        const currentY = window.scrollY;
        const deltaY = Math.abs(currentY - lastScrollY);
        const dt = Math.max(16, now - lastScrollAt);
        lastScrollY = currentY;
        lastScrollAt = now;
        if (deltaY > 480 || (deltaY / dt) > 1.5) {
            fastScrolling = true;
            clearTimeout(fastScrollResetTimer);
            fastScrollResetTimer = window.setTimeout(() => { fastScrolling = false; }, 180);
        }
        if (!scrollSweepFrame) {
            scrollSweepFrame = requestAnimationFrame(() => {
                scrollSweepFrame = 0;
                sweepVisibleSections(fastScrolling);
                if (!document.querySelector(".library-section:not(.is-revealed)")) {
                    window.removeEventListener("scroll", onScroll);
                    root.classList.remove("motion-reveal");
                }
            });
        }
    };
    window.addEventListener("scroll", onScroll, { passive: true });
    window.addEventListener("pageshow", (event) => {
        if (event.persisted) {
            revealAllInstantly();
        }
    });
}

function revealHeroCopy(copy) {
    if (!copy || !animate || isReduced()) {
        return;
    }
    const children = [...copy.children];
    children.forEach((child) => {
        child.getAnimations?.().forEach((animation) => animation.cancel());
    });
    animate(
        children,
        { opacity: [0, 1], transform: ["translateY(10px)", "none"] },
        { duration: 0.3, ease: EASE, delay: stagger(0.025, { startDelay: 0.02 }) },
    );
}

// ---------------------------------------------------------------------------
// 跨页面转场（View Transitions API）：
// - 首页大图、继续观看、高分横图：同源横图连续扩展至详情背景
// - 普通竖海报：不硬拉伸为宽背景，由详情页做短位移 + 淡入
// ---------------------------------------------------------------------------
function clearTransitionNames() {
    document.querySelectorAll("[data-vt-named]").forEach((element) => {
        element.style.viewTransitionName = "";
        element.removeAttribute("data-vt-named");
    });
}

function nameForTransition(element, name) {
    if (element) {
        element.style.viewTransitionName = name;
        element.setAttribute("data-vt-named", "");
    }
}

function bindTransitions() {
    document.addEventListener(
        "click",
        (event) => {
            if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) {
                return;
            }
            const link = event.target.closest('a[href^="/title/"]');
            if (!link) {
                return;
            }
            clearTransitionNames();
            const card = link.closest(".poster-card, .continue-card, .ranked-feature, .home-hero-slide");
            if (!card || isReduced() || !("onpageswap" in window)) {
                return;
            }
            const fromHero = card.classList.contains("home-hero-slide");
            const fromContinue = card.classList.contains("continue-card");
            const fromRanked = card.classList.contains("ranked-feature");
            if (fromHero) {
                card.closest("[data-home-hero]")?.dispatchEvent(new Event("media:navigate"));
            }
            // 倾斜中的海报先复位，避免快照带着旋转与放大
            const tilted = card.querySelector("[data-tilt-bound]");
            if (tilted) {
                resetTiltCard(tilted, true);
            }
            let from = "poster";
            let src = "";
            if (fromHero || fromContinue || fromRanked) {
                const visualSelector = fromHero
                    ? ".home-hero-media"
                    : fromRanked
                        ? ".ranked-feature-card"
                        : "img.media-cover:not(.d-none)";
                const visual = card.querySelector(visualSelector);
                const candidateSrc = visual?.dataset.transitionSrc || "";
                if (visual && candidateSrc) {
                    from = fromHero ? "hero" : fromRanked ? "ranked" : "continue";
                    src = candidateSrc;
                    nameForTransition(visual, "media-hero");
                    nameForTransition(card.querySelector("[data-transition-logo]"), "media-logo");
                    if (fromRanked) {
                        nameForTransition(card.querySelector(".ranked-feature-meta"), "media-meta");
                    }
                }
            }
            // 告诉详情页本次来自哪类卡片与源图路径（layout.html 核对同源后设置 data-vt-from）
            try {
                sessionStorage.setItem(
                    "media-vt",
                    JSON.stringify({ from, src, desktop: root.classList.contains("is-desktop"), path: new URL(link.href).pathname, at: Date.now() }),
                );
            } catch {}
        },
        true,
    );
    window.addEventListener("pageshow", clearTransitionNames);
    window.addEventListener("pagereveal", (event) => {
        if (event.viewTransition) {
            event.viewTransition.finished.then(clearTransitionNames, clearTransitionNames);
        } else {
            clearTransitionNames();
        }
    });
}

function bindAll(scope = document) {
    bindPlaceholders(scope);
    bindTilt(scope);
}

reduceMotionQuery.addEventListener?.("change", () => {
    if (isReduced()) {
        revealAllInstantly();
        destroyAllTilt();
    } else {
        bindTilt();
    }
});

finePointerQuery.addEventListener?.("change", () => {
    if (!isFinePointer()) {
        destroyAllTilt();
    } else {
        bindTilt();
    }
});

// 页面脚本插入新卡片后会调用 bindMediaFallback，这里顺带绑定效果。
const bindMediaFallback = window.bindMediaFallback;
if (typeof bindMediaFallback === "function") {
    window.bindMediaFallback = (scope) => {
        bindMediaFallback(scope);
        bindAll(scope || document);
    };
}

bindAll();
bindReveal();
bindTransitions();
window.MediaEffects = { bind: bindAll, revealHeroCopy };
