// 将主图可见区域下缘的颜色延伸到正文。仅换图和容器变宽/变高时生成，不监听滚动。
(() => {
    const hero = document.querySelector(".home-hero, .detail-hero");
    if (!hero) return;
    const layer = document.createElement("div");
    layer.className = "hero-ambient";
    layer.setAttribute("aria-hidden", "true");
    hero.prepend(layer);
    const reduced = matchMedia("(prefers-reduced-motion: reduce)");
    const current = () => hero.querySelector(".is-selected .home-hero-backdrop, .detail-backdrop--active");
    let width = 0, height = 0, last = "";
    // 任意方向的跨页 View Transition 期间均延后绘制氛围层，防止切换瞬间在底部闪出深灰模糊条。
    let waitingTransition = Boolean(document.documentElement.dataset.vtFrom);

    function paint() {
        if (waitingTransition) return;
        const image = current();
        if (!image || (image.complete && !image.naturalWidth)) {
            layer.replaceChildren();
            last = "";
            return;
        }
        if (!width || !height || !image.complete) return;
        const key = [image.currentSrc, width, height].join("|");
        if (key === last) return;

        // object-fit: cover，横向居中，纵向与主图的百分比锚点一致。
        const scale = Math.max(width / image.naturalWidth, height / image.naturalHeight);
        const w = width / scale, h = height / scale;
        const position = getComputedStyle(image).objectPosition.split(" ");
        const y = (image.naturalHeight - h) * parseFloat(position[1]) / 100;
        const strip = document.createElement("canvas");
        strip.width = 64;
        strip.height = 16;
        const sample = strip.getContext("2d");
        if (!sample) return;
        sample.drawImage(image, (image.naturalWidth - w) / 2, y + h * .68, w, h * .32, 0, 0, 64, 16);

        // 在小画布上模糊，边缘留出滤镜半径。首绘与切图都平滑淡入，不突兀闪出。
        const canvas = document.createElement("canvas");
        canvas.width = 96;
        canvas.height = 48;
        const ctx = canvas.getContext("2d");
        if (!ctx) return;
        ctx.filter = "blur(6px) saturate(145%)";
        ctx.drawImage(strip, -12, -12, 120, 72);
        const previous = layer.lastElementChild;
        layer.replaceChildren(canvas);
        if (!reduced.matches && canvas.animate) {
            if (previous) {
                previous.getAnimations().forEach(animation => animation.cancel());
                layer.prepend(previous);
            }
            const fade = canvas.animate({opacity: [0, 1]}, {duration: previous ? 380 : 420, easing: "ease-out"});
            if (previous) fade.onfinish = () => previous.remove();
        }
        last = key;
    }

    function releaseTransition() {
        if (!waitingTransition) return;
        waitingTransition = false;
        paint();
    }

    // 切走页面（含首页↔详情、侧栏跳转、浏览器后退）前隐藏旧氛围层，避免旧 root 快照底部露出灰暗模糊带。
    hero.addEventListener("media:navigate", () => layer.classList.add("is-navigating"));
    window.addEventListener("pageswap", (event) => {
        if (event.viewTransition) layer.classList.add("is-navigating");
    });
    window.addEventListener("pageshow", () => layer.classList.remove("is-navigating"));
    window.addEventListener("pagereveal", (event) => {
        layer.classList.remove("is-navigating");
        if (event.viewTransition) {
            waitingTransition = true;
            layer.replaceChildren();
            last = "";
            event.viewTransition.finished.then(releaseTransition, releaseTransition);
        } else {
            releaseTransition();
        }
    });
    if (waitingTransition) window.setTimeout(releaseTransition, 650);

    function onImage(event) {
        if (event.target.matches(".home-hero-backdrop, .detail-backdrop") && event.target === current()) paint();
    }
    hero.addEventListener("load", onImage, true);
    hero.addEventListener("error", onImage, true);
    hero.addEventListener("media:backdrop", paint);
    new ResizeObserver(([entry]) => {
        width = Math.round(entry.contentRect.width);
        height = Math.round(entry.contentRect.height);
        paint();
    }).observe(hero);
})();
