"""在运行中的本地首页复测卡片边界。用 uv run --with playwright python scripts/check_home_grid.py。"""

import argparse

from playwright.sync_api import sync_playwright


def check_grid(page, width: int) -> None:
    page.set_viewport_size({"width": width, "height": 900})
    # 先等断点样式生效，再等滚动吸附和 ResizeObserver 完成。
    page.wait_for_function("""width => {
        const header = document.querySelector('[aria-labelledby="recent-added-heading"] > header');
        const rect = header.getBoundingClientRect();
        const cs = getComputedStyle(header);
        const pl = parseFloat(cs.paddingLeft);
        const pr = parseFloat(cs.paddingRight);
        const heading = { left: rect.left + pl, width: rect.width - pl - pr };
        const card = document.querySelector('.media-rail--span-2 .poster-frame').getBoundingClientRect();
        const gap = width >= 992 ? 24 : 16;
        const count = width >= 992 ? 9 : width >= 768 ? 6 : 3;
        const inset = Math.max(width >= 992 ? 44 : 32,
            width >= 1400 ? (width - 1296) / 2 : width >= 1200 ? (width - 1116) / 2 : 0);
        return innerWidth === width && Math.abs(heading.left - inset) < 0.5 &&
            Math.abs(card.width - ((heading.width + gap) / count - gap)) < 0.5;
    }""", arg=width, timeout=5000)
    errors = page.evaluate("""
        async () => {
            const settled = () => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
            await settled();
            const errors = [];
            const gap = innerWidth >= 992 ? 24 : 16;
            const units = innerWidth >= 992 ? 18 : innerWidth >= 768 ? 12 : 6;
            const header = document.querySelector('[aria-labelledby="recent-added-heading"] > header');
            const hRect = header.getBoundingClientRect();
            const hCs = getComputedStyle(header);
            const hPl = parseFloat(hCs.paddingLeft);
            const hPr = parseFloat(hCs.paddingRight);
            const bounds = { left: hRect.left + hPl, right: hRect.right - hPr, width: hRect.width - hPl - hPr };
            const step = (bounds.width + gap) / units;
            const viewport = document.documentElement.clientWidth;
            if (document.documentElement.scrollWidth > viewport) errors.push(['整页横向溢出']);
            function check(el, start, span) {
                const r = el.getBoundingClientRect();
                const x = bounds.left + start * step;
                const w = span * step - gap;
                if (Math.abs(r.left - x) > 0.5 || Math.abs(r.width - w) > 0.5)
                    errors.push([el.className, r.left, x, r.width, w]);
            }
            const rails = [...document.querySelectorAll('.home-grid .media-rail')].filter(r => r.offsetWidth);
            const reference = document.querySelector('[aria-labelledby="recent-added-heading"] .poster-frame');
            if (reference) {
                // 比较旋转前的尺寸，旋转后的外接矩形比海报本身宽。
                const size = getComputedStyle(reference);
                for (const poster of document.querySelectorAll('.genre-fan-poster')) {
                    const actual = getComputedStyle(poster);
                    if (['width', 'height'].some(key => Math.abs(parseFloat(actual[key]) - parseFloat(size[key])) > .5))
                        errors.push(['类型海报尺寸不一致', actual.width, actual.height, size.width, size.height]);
                }
            }
            for (const rail of rails) rail.scrollLeft = 0;
            await settled();
            for (const rail of rails) {
                const cards = rail.querySelectorAll('.poster-frame, .collection-card, .continue-frame, .genre-card');
                const span = cards[0].matches('.poster-frame') ? 2 : cards[0].matches('.collection-card, .genre-card') ? 3 : 6;
                cards.forEach((el, i) => check(el, i * span, span));
                const count = units / span;
                const label = rail.getAttribute('aria-label');
                if (rail.clientWidth !== viewport) errors.push([label, '轨道未延伸到窗口边缘']);
                if (cards.length <= count) continue;
                if (cards[count].getBoundingClientRect().left >= viewport) errors.push([label, '右侧未露出下一张']);
                rail.closest('section').querySelector('[data-rail-next]').click();
                const offset = Math.min(count, cards.length - count);
                if (Math.abs(rail.scrollLeft - offset * span * step) > 1) errors.push([label, '翻页距离错误']);
                if (cards[offset - 1].getBoundingClientRect().right <= 0) errors.push([label, '左侧未露出上一张']);
                rail.scrollLeft = rail.scrollWidth;
                if (Math.abs(cards[cards.length - 1].getBoundingClientRect().right - bounds.right) > 1)
                    errors.push([label, '末张未对齐右缘']);
                rail.scrollLeft = 0;
            }
            const standard = document.querySelector('[aria-labelledby="unwatched-heading"] .poster-frame') || reference;
            for (const row of document.querySelectorAll('.tv-award-row')) {
                check(row.querySelector('.tv-award-row-logo'), 0, 2);
                check(row.querySelector('.tv-award-copy'), 2, units === 12 ? 6 : 4);
                const shown = selector => [...row.querySelectorAll(selector)].filter(el => el.offsetWidth);
                const posters = shown('.tv-award-cover .poster-frame');
                const people = shown('.tv-award-person .poster-frame');
                if (standard) {
                    const expected = getComputedStyle(standard);
                    for (const frame of [...posters, ...people]) {
                        const style = getComputedStyle(frame);
                        for (const key of ['border', 'borderRadius', 'cornerShape', 'boxShadow']) {
                            if (style[key] !== expected[key]) errors.push(['获奖卡片样式不一致', key, style[key]]);
                        }
                        if (!frame.matches('.poster-link [data-tilt-card]')) errors.push(['缺少桌面海报交互']);
                    }
                    for (const poster of posters) {
                        if (Math.abs(poster.getBoundingClientRect().height - standard.getBoundingClientRect().height) > .5)
                            errors.push(['获奖作品海报高度不一致']);
                    }
                }
                const start = units === 18 ? 10 : units === 12 ? 0 : 2;
                if (people.length !== (units - start) / 2 || posters.length !== (units === 6 ? 1 : 3))
                    errors.push(['获奖合集未铺满', posters.length, people.length]);
                posters.forEach((el, i) => check(el, units === 6 ? 0 : units === 12 ? 8 + i : 6 + i, 2));
                people.forEach((el, i) => {
                    check(el, start + i * 2, 2);
                    const card = el.closest('.tv-award-person').getBoundingClientRect();
                    const cover = posters[0].getBoundingClientRect();
                    if (Math.abs(card.height - cover.height) > .5 ||
                        (units !== 12 && Math.abs(card.top - cover.top) > .5)) errors.push(['人物与作品未对齐', i]);
                    const names = el.nextElementSibling;
                    if (names.firstElementChild.getBoundingClientRect().top < card.top + el.offsetHeight - .5 ||
                        names.scrollWidth > names.clientWidth) errors.push(['姓名超出可用空间', names.textContent.trim()]);
                    if (el.offsetHeight <= el.offsetWidth) errors.push(['肖像未纵向延长', i]);
                    for (const line of names.children) {
                        if (line.offsetHeight > parseFloat(getComputedStyle(line).lineHeight) + 1)
                            errors.push(['姓名出现折行', line.textContent]);
                    }
                });
            }
            return errors;
        }
    """)
    if errors:
        raise AssertionError(f"{width}px 下的对齐偏差（元素、实际和目标左缘、实际和目标宽度）{errors[:4]}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=5055)
    parser.add_argument("--channel", help="已安装的 Chromium 浏览器渠道，如 msedge 或 chrome")
    args = parser.parse_args()
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(channel=args.channel)
        page = browser.new_page(reduced_motion="reduce")
        page.goto(f"http://127.0.0.1:{args.port}/", wait_until="domcontentloaded")
        if not page.locator("#recent-added-heading").count():
            raise RuntimeError("请使用包含媒体作品的片库。")
        for width in (320, 390, 767, 768, 991, 992, 1199, 1200, 1366, 1399, 1400, 1440, 1920, 2560):
            check_grid(page, width)
        browser.close()
    print("首页卡片、轨道两端与翻页距离均通过检查。")


if __name__ == "__main__":
    main()
