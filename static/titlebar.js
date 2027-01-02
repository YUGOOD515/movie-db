// 应用标题栏：中央 MovieDB，左侧是导航按钮和后台任务。
// 窗口按钮：Windows 在右侧由页面绘制；macOS 用系统自己的红黄绿按钮，页面只在左侧让出位置。
//
// 浏览器里只显示品牌；窗口按钮在 MovieDB 桌面窗口里出现，需要外壳提供两样东西：
//   1. pywebview.api.window_action，供键盘按钮、兼容模式和 macOS 拖动使用
//   2. 状态变化时派发 window 事件 "moviedb:window"，detail = {maximized, fullscreen, focused}（字段可缺省）
// 桌面窗口的拖动、双击、边缘缩放由系统处理。
// 网址加 ?window=mac 或 ?window=win 可在浏览器里预览（本标签页内保持，?window=1 按当前系统选），?window=0 退出。
// 预览 macOS 时红黄绿按钮是画出来的，真实窗口里不画。
(() => {
    const bar = document.querySelector("[data-titlebar]");
    if (!bar) return;
    const root = document.documentElement;
    const controls = bar.querySelector("[data-window-controls]");
    const toggle = controls.querySelector('[data-window-action="toggle"]');
    const hero = document.querySelector(".home-hero, .detail-hero");
    const clamp = value => Math.max(0, Math.min(1, value));

    // ---- 与主视觉衔接：离开海报的最后一段，斜向压暗渐隐、磨砂渐显 ----
    let heroBottom = 0, painted = -1;
    function paint() {
        const progress = hero ? clamp((scrollY - heroBottom + 260) / 140) : clamp(scrollY / 48);
        if (Math.abs(progress - painted) < 0.004) return;
        painted = progress;
        bar.style.setProperty("--bar-p", progress.toFixed(3));
        root.toggleAttribute("data-bar-over-art", Boolean(hero) && progress < 0.5);
    }
    function measure() {
        if (hero) heroBottom = hero.getBoundingClientRect().bottom + scrollY;
        painted = -1;
        paint();
    }
    addEventListener("scroll", paint, { passive: true });
    measure();

    // 取当前画面上缘的平均色，压暗层沿用画面自己的色调；浅色主题遇到亮画面时改用浅色压层和深色文字。
    if (hero) {
        new ResizeObserver(measure).observe(hero);
        const canvas = document.createElement("canvas");
        canvas.width = 8; canvas.height = 2;
        const context = canvas.getContext("2d", { willReadFrequently: true });
        let last = "";
        const sample = () => {
            const image = hero.querySelector(".is-selected .home-hero-backdrop, .detail-backdrop--active");
            if (!image?.complete || !image.naturalWidth || !context || image.currentSrc === last) return;
            try {
                context.drawImage(image, 0, 0, image.naturalWidth, image.naturalHeight * 0.2, 0, 0, 8, 2);
                const data = context.getImageData(0, 0, 8, 2).data;
                const sum = [0, 0, 0];
                for (let i = 0; i < data.length; i += 4) for (let c = 0; c < 3; c += 1) sum[c] += data[i + c];
                const tone = sum.map(value => value / 16);
                const light = (0.2126 * tone[0] + 0.7152 * tone[1] + 0.0722 * tone[2]) / 255;
                const bright = light > 0.62 && root.dataset.bsTheme === "light";
                bar.style.setProperty("--bar-tone", tone.map(value => Math.round(bright ? 255 - (255 - value) * 0.3 : value * 0.24)).join(" "));
                root.dataset.barInk = bright ? "dark" : "light";
                last = image.currentSrc;
            } catch { /* 跨域图片读不到颜色时保留默认压暗 */ }
        };
        hero.addEventListener("load", sample, true);
        hero.addEventListener("media:backdrop", sample);
        new MutationObserver(sample).observe(hero, { subtree: true, attributeFilter: ["class"] });
        new MutationObserver(() => { last = ""; sample(); }).observe(root, { attributeFilter: ["data-bs-theme"] });
        sample();
    }

    // ---- 窗口按钮 ----
    const store = {
        get(key) { try { return sessionStorage.getItem(key); } catch { return null; } },
        set(key, value) { try { sessionStorage.setItem(key, value); } catch { /* 存储不可用时只在当前页有效 */ } },
    };
    const system = /Mac/i.test(navigator.platform) ? "mac" : "win";
    let moving = 0;
    let maximized = false, enabled = false, known = {};
    function apply(state = {}) {
        // 换页后外壳不会重发状态，记住它，新页面首帧就按正确的位置排
        known = { ...known, ...state };
        store.set("window-state", JSON.stringify({ maximized: known.maximized, fullscreen: known.fullscreen }));
        if ("maximized" in state) {
            maximized = Boolean(state.maximized);
            const label = maximized ? "还原" : "最大化";
            toggle.toggleAttribute("data-maximized", maximized);
            root.toggleAttribute("data-window-maximized", maximized);
            toggle.setAttribute("aria-label", label);
            toggle.title = label;
        }
        if ("fullscreen" in state && Boolean(state.fullscreen) !== root.hasAttribute("data-window-fullscreen")) {
            // 只有进出全屏才滑动，换页时直接在位
            root.setAttribute("data-window-moving", "");
            clearTimeout(moving);
            moving = setTimeout(() => root.removeAttribute("data-window-moving"), 400);
            root.toggleAttribute("data-window-fullscreen", Boolean(state.fullscreen));
        }
        if ("focused" in state) bar.toggleAttribute("data-inactive", !state.focused);
    }
    function enable(run, kind, drawn) {
        if (enabled) return;
        enabled = true;
        root.setAttribute("data-window-chrome", kind);
        controls.hidden = !drawn;
        if (kind === "mac" && drawn) document.body.append(controls); // 系统按钮总在页面之上，侧边栏打开时也一样
        try { apply(JSON.parse(store.get("window-state")) || {}); } catch { /* 没有记录 */ }
        controls.addEventListener("click", event => {
            const button = event.target.closest("[data-window-action]");
            if (button) run(button.dataset.windowAction);
        });
        const drag = bar.querySelector("[data-window-drag]");
        if (kind === "mac" && !drawn) {
            // 只在空白区通知一次，AppKit 使用原始按下事件处理拖动、双击和跨桌面移动。
            drag.addEventListener("mousedown", event => {
                if (event.button === 0 && !event.ctrlKey) run("drag");
            });
        } else if (!window.pywebview && !store.get("window-shell")) {
            drag.addEventListener("dblclick", () => run("toggle"));
        }
        apply({ focused: document.hasFocus() });
        addEventListener("focus", () => apply({ focused: true }));
        addEventListener("blur", () => apply({ focused: false }));
        addEventListener("moviedb:window", event => apply(event.detail));
    }
    const connect = () => {
        const api = window.pywebview?.api;
        if (!api?.window_action) return;
        store.set("window-shell", system);
        enable(action => api.window_action(action), system, system === "win");
    };
    // 接口要等页面载入后才就绪；同一窗口里第二页起直接排好，导航按钮不会先靠左再跳开
    if (store.get("window-shell")) enable(action => window.pywebview?.api?.window_action?.(action), system, system === "win");
    connect();
    addEventListener("pywebviewready", connect);

    const asked = new URLSearchParams(location.search).get("window");
    if (asked !== null) store.set("window-preview", asked);
    const preview = asked ?? store.get("window-preview");
    if (preview && preview !== "0" && !window.pywebview) enable(action => {
        if (action === "toggle") apply({ maximized: !maximized });
        else window.showAppToast?.(action === "close" ? "预览：窗口会隐藏到后台" : "预览：窗口会最小化", "info");
    }, ["mac", "win"].includes(preview) ? preview : system, true);
})();
