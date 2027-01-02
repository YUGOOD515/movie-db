// 发现页「剧集热度」筛选、分页与无刷新切换。预览弹窗见 tv-preview.js。
(() => {
    const iconUrl = document.body.dataset.iconUrl || "";

    function escapeHtml(text) {
        return String(text ?? "")
            .replace(/&/g, "&amp;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;")
            .replace(/"/g, "&quot;")
            .replace(/'/g, "&#39;");
    }

    function iconSvg(name, className = "") {
        return `<svg class="app-icon ${className}" width="16" height="16" aria-hidden="true" focusable="false" data-icon="${name}"><use href="${escapeHtml(iconUrl)}#${name}"></use></svg>`;
    }

    function attrJson(obj) {
        return escapeHtml(JSON.stringify(obj));
    }

    // 发现页复用服务端卡片。快照没有动态查询能力，直接在本页的百强中筛选。
    const board = document.querySelector("[data-tv-board]");
    if (board) {
        const more = board.querySelector("[data-chart-more]");
        const grid = board.querySelector("[data-chart-grid]");
        const status = board.querySelector("[data-chart-status]");
        const snapshot = board.hasAttribute("data-snapshot");
        const discover = board.hasAttribute("data-discover");
        // 旧快照没有分页按钮，筛选时仍需显示所有命中项。
        const pageSize = Number(board.dataset.snapshot) || Infinity;
        let snapshotShown = pageSize;
        // 原生 lazy 会提前请求数屏外的图片。这里只加载可视区和紧邻下一行。
        function reveal(image) {
            image.src = image.dataset.chartSrc;
            image.removeAttribute("data-chart-src");
        }
        const pictures = "IntersectionObserver" in window ? new IntersectionObserver(entries => {
            for (const entry of entries) {
                if (!entry.isIntersecting || !entry.target.dataset.chartSrc) continue;
                pictures.unobserve(entry.target);
                reveal(entry.target);
            }
        }, {rootMargin: "64px 0px"}) : null;
        function observeCards(container) {
            for (const image of container.querySelectorAll("[data-chart-src]")) {
                if (pictures) pictures.observe(image);
                else if (!image.closest("[hidden]")) reveal(image);
            }
        }
        observeCards(board);
        function updateCounts(prefix, rows = [...board.querySelectorAll("[data-tv-id]:not([hidden])")]) {
            const count = rows.filter(row => row.dataset.inLibrary === "1").length;
            board.querySelector("[data-chart-total]").textContent = `${prefix} ${rows.length} 部剧集`;
            const owned = board.querySelector("[data-chart-library]");
            owned.hidden = !count;
            owned.textContent = `库内已有 ${count} 部`;
            const empty = board.querySelector("[data-chart-empty]");
            if (empty) empty.hidden = rows.length > 0;
        }
        function snapshotMatches(row, genre, country) {
            return !(genre && !row.dataset.genres.split(" ").includes(genre))
                && !(country && !row.dataset.countries.split(" ").includes(country));
        }
        function applySnapshotPage() {
            const genre = board.querySelector('[data-filter="genre"]')?.value || "";
            const country = board.querySelector('[data-filter="country"]')?.value || "";
            const rows = [...board.querySelectorAll("[data-tv-id]")];
            const matched = rows.filter(row => snapshotMatches(row, genre, country));
            for (const row of rows) row.hidden = true;
            for (const row of matched.slice(0, snapshotShown)) row.hidden = false;
            const top = board.querySelector("[data-chart-top]");
            if (top) top.hidden = !top.querySelector("[data-tv-id]:not([hidden])");
            updateCounts("共", matched);
            if (!pictures) observeCards(board);
            if (more) more.parentElement.hidden = matched.length <= snapshotShown;
        }
        if (snapshot && !discover) applySnapshotPage();
        board.addEventListener("change", event => {
            if (!event.target.matches("[data-filter]")) return;
            const genre = board.querySelector('[data-filter="genre"]').value;
            const country = board.querySelector('[data-filter="country"]').value;
            if (snapshot) {
                snapshotShown = pageSize;
                applySnapshotPage();
                return;
            }
            const url = new URL(board.querySelector(".tv-chart-controls a.active").href);
            for (const [key, value] of Object.entries({genre, country})) {
                if (value) url.searchParams.set(key, value);
                else url.searchParams.delete(key);
            }
            status.textContent = "正在筛选…";
            location.assign(url);
        });
        window.addEventListener("pageshow", event => {
            if (!event.persisted || board.hasAttribute("data-snapshot")) return;
            const params = new URLSearchParams(location.search);
            for (const select of board.querySelectorAll("[data-filter]")) {
                select.value = params.get(select.dataset.filter) || "";
                window.syncSelect?.(select);
            }
            status.textContent = "";
        });
        let failed = false;
        function loadNearEnd() {
            if (!more?.isConnected || failed || !window.scrollY || !more.getClientRects().length) return;
            if (more.getBoundingClientRect().top <= innerHeight + 600) more.click();
        }
        // 先等一次实际滚动，避免大屏首次打开时直接拉取第二页。
        if (more) window.addEventListener("scroll", loadNearEnd, { passive: true });
        more?.addEventListener("click", async event => {
            event.preventDefault();
            if (more.getAttribute("aria-busy") === "true") return;
            if (more.hasAttribute("data-chart-local-more")) {
                snapshotShown += pageSize;
                applySnapshotPage();
                window.bindMediaFallback?.(grid);
                return;
            }
            more.setAttribute("aria-busy", "true");
            failed = false;
            more.textContent = "正在加载…";
            const columns = getComputedStyle(grid).gridTemplateColumns.split(" ").length;
            const count = columns + (columns - grid.childElementCount % columns) % columns;
            const skeletons = Array.from({length: count}, () => {
                const card = document.createElement("div");
                card.setAttribute("aria-hidden", "true");
                card.innerHTML = '<div class="ratio ratio-poster squircle-card bg-body-tertiary"></div>' +
                    '<div class="placeholder col-9 rounded mt-2"></div><div class="placeholder col-6 rounded"></div>';
                grid.append(card);
                return card;
            });
            try {
                const response = await fetch(more.href);
                if (!response.ok) throw new Error();
                const doc = new DOMParser().parseFromString(await response.text(), "text/html");
                const next = doc.querySelector("[data-chart-grid]");
                if (!next || doc.querySelector("[data-chart-unavailable]")) throw new Error();
                const seen = new Set([...board.querySelectorAll("[data-tv-id]")].map(row => row.dataset.tvId));
                for (const row of next.querySelectorAll("[data-tv-id]")) {
                    if (seen.has(row.dataset.tvId)) continue;
                    seen.add(row.dataset.tvId);
                    grid.append(row);
                    observeCards(row);
                }
                window.bindMediaFallback?.(grid);
                if (discover) updateCounts("已加载");
                const link = doc.querySelector("[data-chart-more]");
                if (link) more.href = link.getAttribute("href");
                else more.parentElement.remove();
                more.textContent = "加载更多";
            } catch {
                failed = true;
                more.textContent = "加载失败，点击重试";
            } finally {
                skeletons.forEach(card => card.remove());
                more.removeAttribute("aria-busy");
            }
        });
    }

    // -----------------------------------------------------------------------
    // 主页「剧集热度」无刷新切换（TMDB 每日 / 每周）
    // -----------------------------------------------------------------------
    const homeSection = document.querySelector("[data-tv-home-charts]");
    if (!homeSection) return;

    let chartsData = {};
    const seedEl = homeSection.querySelector("[data-tv-charts-seed]");
    if (seedEl) {
        try { chartsData = JSON.parse(seedEl.textContent || "{}"); } catch {}
    }

    const currentSource = "global";
    let currentPeriod = homeSection.dataset.activePeriod || "day";
    const top3WrapEl = homeSection.querySelector("[data-tv-home-top3-wrap]");
    const top3El = homeSection.querySelector("[data-tv-home-top3]");
    const railTrackEl = homeSection.querySelector("[data-tv-home-rail-track]");
    const railEl = homeSection.querySelector("[data-tv-home-rail]");
    const allLinkEl = homeSection.querySelector("[data-tv-home-all]");
    const metaEl = homeSection.querySelector("[data-tv-home-meta]");
    const emptyEl = homeSection.querySelector("[data-tv-home-empty]");
    const apiUrl = homeSection.dataset.apiUrl || "/api/tv/charts";
    const baseChartsUrl = homeSection.dataset.chartsUrl || "/tv/charts";

    function renderRankedCardHtml(item, rank) {
        const hasBackdrop = Boolean(item.backdrop_url);
        let imgHtml = "";
        if (hasBackdrop) {
            if (item.is_portrait_backdrop) {
                imgHtml = `<img class="media-cover tv-portrait-bg-blur" src="${escapeHtml(item.backdrop_url)}" alt="" width="640" height="360" loading="lazy" referrerpolicy="no-referrer" data-media-image>` +
                          `<img class="tv-portrait-bg-inset" src="${escapeHtml(item.poster_url || item.backdrop_url)}" alt="${escapeHtml(item.title)}海报" width="240" height="360" loading="lazy" referrerpolicy="no-referrer" data-media-image>`;
            } else {
                const transAttr = item.transition_src ? ` data-transition-src="${escapeHtml(item.transition_src)}"` : "";
                imgHtml = `<img class="media-cover" src="${escapeHtml(item.backdrop_url)}"${transAttr} alt="${escapeHtml(item.title)}剧照" width="960" height="540" loading="lazy" referrerpolicy="no-referrer" data-media-image>`;
            }
        }
        const fallbackClass = hasBackdrop ? " d-none" : "";
        const logoHtml = item.logo_url
            ? `<img class="ranked-feature-logo flex-shrink-1" data-transition-logo src="${escapeHtml(item.logo_url)}" alt="${escapeHtml(item.title)}" width="320" height="120" data-media-logo>`
            : "";
        const titleHtml = `<span class="tv-ranked-title fw-bold${item.logo_url ? " visually-hidden" : ""}" data-logo-fallback>${escapeHtml(item.title)}</span>`;
        const yearHtml = item.year ? `<span>${escapeHtml(item.year)}</span>` : "";
        const ratingHtml = item.rating !== null && item.rating !== undefined
            ? `<span>${Number(item.rating).toFixed(1)}</span>`
            : "";
        const libHtml = item.in_library ? `<span class="tv-lib-badge tv-lib-badge--corner-top">库内</span>` : "";
        const actionHtml = item.in_library && item.detail_url
            ? `<a class="continue-detail-link position-absolute top-0 start-0 w-100 h-100" href="${escapeHtml(item.detail_url)}" aria-label="查看库内剧集《${escapeHtml(item.title)}》详情"></a>`
            : `<button class="continue-detail-link tv-preview-trigger position-absolute top-0 start-0 w-100 h-100 border-0 bg-transparent p-0" type="button" data-tv-preview="${attrJson(item.preview)}" aria-label="预览剧集《${escapeHtml(item.title)}》"></button>`;
        const cardTrans = item.transition_src ? ` data-transition-src="${escapeHtml(item.transition_src)}"` : "";

        return `
        <div class="col">
            <article class="ranked-feature">
                <span class="ranked-number" aria-hidden="true">${rank}</span>
                <div class="ranked-feature-card squircle-card ratio ratio-16x9 overflow-hidden bg-body-tertiary shadow-sm position-relative"${cardTrans}>
                    <div class="ranked-feature-visual">
                        ${imgHtml}
                        <span class="image-fallback position-absolute top-0 start-0 w-100 h-100 align-items-center justify-content-center fs-2 text-body-secondary${fallbackClass}" aria-hidden="true">${iconSvg("tv", "")}</span>
                        <span class="ranked-feature-overlay position-absolute top-0 start-0 w-100 h-100" aria-hidden="true"></span>
                        ${libHtml}
                        <div class="ranked-feature-content position-absolute bottom-0 start-0 end-0 d-flex align-items-end justify-content-between gap-3 p-3 p-lg-4 text-white">
                            ${logoHtml}${titleHtml}
                            <div class="ranked-feature-meta d-flex align-items-center gap-2 ms-auto flex-shrink-0 small fw-semibold">${yearHtml}${ratingHtml}</div>
                        </div>
                        ${actionHtml}
                    </div>
                </div>
            </article>
        </div>`;
    }

    function renderPosterCardHtml(item) {
        const hasPoster = Boolean(item.poster_url);
        const imgHtml = hasPoster
            ? `<img class="media-cover" src="${escapeHtml(item.poster_url)}" alt="${escapeHtml(item.title)}海报" width="500" height="750" loading="lazy" referrerpolicy="no-referrer" data-media-image>`
            : "";
        const fallbackClass = hasPoster ? " d-none" : "";
        const rankHtml = item.rank ? `<span class="tv-rank-mark">${item.rank}</span>` : "";
        const libHtml = item.in_library ? `<span class="tv-lib-badge tv-lib-badge--corner">库内</span>` : "";
        const yearHtml = item.year ? `<span class="text-nowrap flex-shrink-0">${escapeHtml(item.year)}</span>` : "";
        const ratingHtml = item.rating !== null && item.rating !== undefined
            ? `<span class="text-nowrap flex-shrink-0">${Number(item.rating).toFixed(1)}</span>`
            : "";
        const inner = `
            <span class="poster-frame squircle-card ratio ratio-poster d-block overflow-hidden bg-body-tertiary shadow-sm" data-tilt-card>
                <span class="tv-poster-inner">
                    ${imgHtml}
                    <span class="image-fallback position-absolute top-0 start-0 w-100 h-100 align-items-center justify-content-center fs-2 text-body-secondary${fallbackClass}" aria-hidden="true">${iconSvg("tv", "")}</span>
                    ${rankHtml}
                    ${libHtml}
                </span>
            </span>
            <span class="d-block pt-3">
                <span class="d-block text-truncate fw-semibold mb-1">${escapeHtml(item.title)}</span>
                <span class="d-flex align-items-center gap-2 small text-body-secondary">${yearHtml}${ratingHtml}</span>
            </span>`;

        const wrapped = item.in_library && item.detail_url
            ? `<a class="poster-link d-block h-100 text-body text-decoration-none" href="${escapeHtml(item.detail_url)}" aria-label="查看库内剧集《${escapeHtml(item.title)}》详情">${inner}</a>`
            : `<button class="poster-link tv-poster-btn d-block w-100 h-100 text-body text-start border-0 bg-transparent p-0" type="button" data-tv-preview="${attrJson(item.preview)}" aria-label="预览剧集《${escapeHtml(item.title)}》">${inner}</button>`;

        return `<div class="media-rail-item"><article class="poster-card tv-poster-card h-100">${wrapped}</article></div>`;
    }

    function updateButtons() {
        homeSection.querySelectorAll("[data-tv-period]").forEach((btn) => {
            const active = btn.dataset.tvPeriod === currentPeriod;
            btn.classList.toggle("active", active);
            btn.setAttribute("aria-pressed", active ? "true" : "false");
        });
        if (allLinkEl) {
            allLinkEl.href = `${baseChartsUrl}?source=${encodeURIComponent(currentSource)}&period=${encodeURIComponent(currentPeriod)}`;
        }
    }

    function renderHomeChart(chart) {
        updateButtons();
        const top3 = chart?.top3 || [];
        const rail = chart?.rail || [];
        const hasItems = top3.length > 0;
        if (emptyEl) emptyEl.classList.toggle("d-none", hasItems);
        if (top3WrapEl) top3WrapEl.classList.toggle("d-none", !hasItems);
        if (top3El) {
            top3El.innerHTML = top3.map((item, idx) => renderRankedCardHtml(item, idx + 1)).join("");
        }
        if (railTrackEl && railEl) {
            railEl.classList.toggle("d-none", rail.length === 0);
            railTrackEl.innerHTML = rail.map(renderPosterCardHtml).join("");
            railEl.scrollLeft = 0;
            railEl.dispatchEvent(new Event("scroll"));
        }
        if (metaEl) {
            const parts = [];
            if (chart?.in_library_count > 0) parts.push(`库内有 ${chart.in_library_count} 部`);
            if (chart?.updated_label) parts.push(chart.updated_label + (chart.stale ? " · 离线缓存" : ""));
            metaEl.textContent = parts.join(" · ");
            metaEl.classList.toggle("d-none", parts.length === 0);
        }
        window.bindMediaFallback?.(homeSection);
    }

    async function selectChart(period) {
        const source = currentSource;
        currentPeriod = period;
        const key = `${source}_${period}`;
        if (chartsData[key]) {
            renderHomeChart(chartsData[key]);
            return;
        }
        updateButtons();
        try {
            const res = await fetch(`${apiUrl}?source=${encodeURIComponent(source)}&period=${encodeURIComponent(period)}`, {
                headers: { Accept: "application/json" },
            });
            if (!res.ok) return;
            const body = await res.json();
            if (body?.chart) {
                chartsData[key] = body.chart;
                if (currentPeriod === period) {
                    renderHomeChart(body.chart);
                }
            }
        } catch {}
    }

    homeSection.addEventListener("click", (event) => {
        const periodBtn = event.target.closest("[data-tv-period]");
        if (periodBtn) {
            const next = periodBtn.dataset.tvPeriod;
            if (next && next !== currentPeriod) selectChart(next);
        }
    });
})();
