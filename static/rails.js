// 横向轨道的左右翻页按钮（templates/_ui.html 的 rail_nav）。
// 首页按整栏排版，溢出时触屏也显示翻页按钮。详情页触屏沿用露出部分卡片的滑动提示。
(() => {
    const fine = matchMedia("(hover: hover) and (pointer: fine)");
    const reduced = matchMedia("(prefers-reduced-motion: reduce)");

    for (const nav of document.querySelectorAll("[data-rail-nav]")) {
        const scope = nav.closest("section") || document;
        const homeGrid = nav.closest(".home-grid");
        const prev = nav.querySelector("[data-rail-prev]"), next = nav.querySelector("[data-rail-next]");
        const rails = [...scope.querySelectorAll(nav.dataset.railNav || ".media-rail")];
        if (!rails.length) continue;
        // 剧集按季分成多条轨道，只控制当前显示的那条。
        const rail = () => rails.find(item => item.offsetParent) || rails[0];
        let frame = 0;

        function update() {
            frame = 0;
            const target = rail();
            const overflow = target.scrollWidth > target.clientWidth + 1;
            nav.hidden = !overflow || (!fine.matches && !homeGrid);
            prev.disabled = target.scrollLeft <= 1;
            next.disabled = target.scrollLeft + target.clientWidth >= target.scrollWidth - 1;
        }
        const schedule = () => { if (!frame) frame = requestAnimationFrame(update); };

        // 末张之后不需要间距。首页按内容区计算，详情页允许露出到屏幕边缘。
        function page(direction) {
            const target = rail();
            const items = target.querySelectorAll(".media-rail-item");
            if (items.length < 2) return;
            const first = items[0].getBoundingClientRect();
            const step = items[1].getBoundingClientRect().left - first.left;
            const edge = parseFloat(getComputedStyle(target).scrollPaddingLeft) || 0;
            const available = target.clientWidth - (homeGrid ? 2 : 1) * edge;
            const count = Math.max(1, 1 + Math.floor((available - first.width + 1) / step));
            target.scrollBy({ left: direction * count * step, behavior: reduced.matches ? "auto" : "smooth" });
        }

        prev.addEventListener("click", () => page(-1));
        next.addEventListener("click", () => page(1));
        const resize = new ResizeObserver(schedule);
        rails.forEach(item => {
            item.addEventListener("scroll", schedule, { passive: true });
            resize.observe(item);
            // 首页轨道的卡宽和两端留白可能晚于外层窗口更新。
            if (homeGrid) resize.observe(item.querySelector(".media-rail-track"), { box: "border-box" });
        });
        // 切换季度后轨道换成另一条
        scope.addEventListener("click", event => { if (event.target.closest("[data-season-target]")) setTimeout(schedule); });
        fine.addEventListener("change", schedule);
        update();
    }
})();
