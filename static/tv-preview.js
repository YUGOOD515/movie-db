// 发现页剧集与人物共用预览弹窗。
(() => {
    const iconUrl = document.body.dataset.iconUrl || "";
    const modalEl = document.getElementById("tv-preview-modal");
    if (!modalEl) return;

    let activeSeq = 0;
    let personHistory = null;
    let lastTrigger = null;
    let lastCreditUrl = "";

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

    const showPane = modalEl.querySelector("[data-preview-show]");
    const personPane = modalEl.querySelector("[data-preview-person]");
    const skeleton = modalEl.querySelector("[data-preview-skeleton]");
    const backBtn = modalEl.querySelector("[data-preview-back]");
    const titleEl = modalEl.querySelector("[data-preview-title]");

    modalEl.addEventListener("show.bs.modal", ({ relatedTarget }) => {
        lastTrigger = relatedTarget || lastTrigger;
        let cancelled = false;
        const onKey = event => {
            if (event.key === "Escape") cancelled = true;
        };
        document.addEventListener("keydown", onKey);
        modalEl.addEventListener("shown.bs.modal", () => {
            document.removeEventListener("keydown", onKey);
            if (cancelled) window.bootstrap.Modal.getInstance(modalEl)?.hide();
        }, { once: true });
        modalEl.addEventListener("hidden.bs.modal", () => {
            personHistory = null;
            lastTrigger?.focus({ preventScroll: true });
        }, { once: true });
    });

    function setMode(mode) {
        const person = mode === "person";
        showPane.classList.toggle("d-none", person);
        personPane.classList.toggle("d-none", !person);
        modalEl.classList.toggle("is-person", person);
        modalEl.classList.toggle("is-show", !person);
        backBtn.classList.toggle("d-none", !(personHistory && !person));
        titleEl.id = person ? "" : "tv-preview-title";
        const personName = modalEl.querySelector("[data-person-name]");
        if (personName) personName.id = person ? "tv-preview-title" : "";
    }

    function setLoading(loading) {
        skeleton.hidden = !loading;
        modalEl.classList.toggle("is-loading", loading);
    }

    function bindOverview(textEl, toggle) {
        if (!textEl || !toggle) return;
        let expanded = false;
        const update = () => {
            if (!textEl.clientHeight) return;
            toggle.hidden = !expanded && textEl.scrollHeight <= textEl.clientHeight + 1;
        };
        const setExpanded = value => {
            expanded = value;
            textEl.classList.toggle("is-clamped", !value);
            toggle.setAttribute("aria-expanded", String(value));
            toggle.textContent = value ? "收起简介" : "展开简介";
            update();
        };
        toggle.onclick = () => setExpanded(!expanded);
        setExpanded(false);
        requestAnimationFrame(update);
    }

    // 片名位置优先显示 logo。补全资料期间先空着这一格，logo 到了直接淡入；
    // 超过 1.4 秒还没有、或没有这张图时显示文字片名，不让两者来回闪。读屏始终读文字片名。
    let titleTimer = 0;
    let titleShown = false; // 文字片名已经露面：等 logo 真正载入后再换，中间不留空
    function paintTitle(text, url, pending) {
        const logo = modalEl.querySelector("[data-preview-logo]");
        clearTimeout(titleTimer);
        const reveal = () => { titleShown = true; titleEl.classList.remove("visually-hidden"); logo.classList.add("d-none"); logo.classList.remove("is-in"); };
        titleEl.textContent = text;
        if (url && logo.dataset.for === url && !logo.classList.contains("d-none")) return;
        if (pending || url && !titleShown) titleEl.classList.add("visually-hidden");
        if (pending) titleShown = false;
        logo.classList.add("d-none");
        logo.classList.remove("is-in");
        logo.dataset.for = url || "";
        logo.alt = "";
        if (!url && !pending) { logo.removeAttribute("src"); reveal(); return; }
        titleTimer = setTimeout(reveal, 1400);
        if (!url) return;
        logo.onload = () => {
            if (logo.dataset.for !== url) return;
            clearTimeout(titleTimer);
            titleShown = false;
            titleEl.classList.add("visually-hidden");
            logo.classList.remove("d-none");
            requestAnimationFrame(() => requestAnimationFrame(() => logo.classList.add("is-in")));
        };
        logo.onerror = () => { if (logo.dataset.for === url) { clearTimeout(titleTimer); reveal(); } };
        logo.src = url;
    }

    function renderShow(data, { pending = false } = {}) {
        if (!data) return;
        setMode("show");
        const hero = modalEl.querySelector("[data-preview-hero]");
        const backdrop = modalEl.querySelector("[data-preview-backdrop]");
        const original = modalEl.querySelector("[data-preview-original]");
        const meta = modalEl.querySelector("[data-preview-meta]");
        const ratings = modalEl.querySelector("[data-preview-ratings]");
        const honors = modalEl.querySelector("[data-preview-honors]");
        const overview = modalEl.querySelector("[data-preview-overview]");
        const overviewToggle = modalEl.querySelector("[data-preview-overview-toggle]");
        const links = modalEl.querySelector("[data-preview-links]");
        const detailLink = modalEl.querySelector("[data-preview-detail-link]");

        const backdropSrc = data.backdrop_url || data.poster_url || "";
        hero.classList.toggle("is-portrait-backdrop", Boolean(data.is_portrait_backdrop || (!data.backdrop_url && data.poster_url)));
        if (backdropSrc) {
            backdrop.src = backdropSrc;
            backdrop.classList.remove("d-none");
            backdrop.onerror = () => backdrop.classList.add("d-none");
        } else {
            backdrop.removeAttribute("src");
            backdrop.classList.add("d-none");
        }

        const isMovie = data.media_type === "movie";
        const showTitle = data.title || (isMovie ? "未命名电影" : "未命名剧集");
        paintTitle(showTitle, data.logo_url, pending);

        if (data.original_title && data.original_title !== data.title) {
            original.textContent = data.original_title;
            original.classList.remove("d-none");
        } else {
            original.textContent = "";
            original.classList.add("d-none");
        }

        const metaParts = [];
        if (data.year) metaParts.push(escapeHtml(data.year));
        if (isMovie) {
            if (data.runtime_label) metaParts.push(escapeHtml(data.runtime_label));
            if (data.director) metaParts.push(escapeHtml(data.director));
        } else if (data.seasons_count) {
            metaParts.push(`共 ${escapeHtml(data.seasons_count)} 季`);
        }
        if (!isMovie && data.network) metaParts.push(escapeHtml(data.network));
        if (Array.isArray(data.countries) && data.countries.length) metaParts.push(escapeHtml(data.countries.join(" / ")));
        if (Array.isArray(data.genres) && data.genres.length) metaParts.push(escapeHtml(data.genres.join(" / ")));
        meta.innerHTML = metaParts.join('<span class="tv-preview-dot">·</span>');

        if (Array.isArray(data.ratings) && data.ratings.length) {
            ratings.innerHTML = data.ratings.map(r => `
                <span class="detail-rating-item" title="${escapeHtml(r.label)} ${escapeHtml(r.score)}">
                    ${r.icon ? `<img class="detail-rating-logo detail-rating-logo--${escapeHtml(r.key)}" src="${escapeHtml(r.icon)}" alt="${escapeHtml(r.label)}">` : `<span class="small text-body-secondary">${escapeHtml(r.label)}</span>`}
                    <span class="detail-rating-score detail-rating-score--${escapeHtml(r.key)}">${escapeHtml(r.score)}</span>
                </span>
            `).join("");
            ratings.classList.remove("d-none");
        } else {
            ratings.innerHTML = "";
            ratings.classList.add("d-none");
        }

        const honor = Array.isArray(data.honors) ? data.honors[0] : null;
        if (honor) {
            const wordmark = honor.logo_kind === "wordmark" ? " detail-award-logo--wordmark" : "";
            honors.innerHTML = `
                <a class="detail-rating-item detail-award small fw-semibold" href="${escapeHtml(honor.href)}" title="${escapeHtml(honor.award_name)} · ${escapeHtml(honor.edition_label)} ${escapeHtml(honor.category)}">
                    ${honor.logo_url ? `<span class="detail-award-logo tv-award-emblem${wordmark}" style="--emblem: url('${escapeHtml(honor.logo_url)}')" aria-hidden="true"></span>` : ""}
                    <span>${escapeHtml(honor.category || honor.award_name)}</span>
                </a>`;
            honors.classList.remove("d-none");
        } else {
            honors.innerHTML = "";
            honors.classList.add("d-none");
        }

        overview.textContent = data.overview || (pending ? "" : isMovie ? "暂无影片简介。" : "暂无剧情简介。");
        overview.classList.toggle("is-pending", pending && !data.overview);
        bindOverview(overview, overviewToggle);

        const extLinks = Array.isArray(data.external_links) ? data.external_links : [];
        links.innerHTML = extLinks.map(link => `
            <a class="tv-preview-extlink" href="${escapeHtml(link.url)}" target="_blank" rel="noopener noreferrer">
                ${escapeHtml(link.label)}${iconSvg("external-link", "")}
            </a>
        `).join("");

        if (data.in_library && data.detail_url) {
            detailLink.href = data.detail_url;
            detailLink.classList.remove("d-none");
        } else {
            detailLink.classList.add("d-none");
        }
    }

    function renderPerson(data) {
        if (!data) return;
        setMode("person");
        const portrait = modalEl.querySelector("[data-person-portrait]");
        const fallback = modalEl.querySelector("[data-person-portrait-fallback]");
        const name = modalEl.querySelector("[data-person-name]");
        const secondary = modalEl.querySelector("[data-person-secondary]");
        const meta = modalEl.querySelector("[data-person-meta]");
        const overview = modalEl.querySelector("[data-person-overview]");
        const overviewToggle = modalEl.querySelector("[data-person-overview-toggle]");
        const links = modalEl.querySelector("[data-person-links]");
        const awardsWrap = modalEl.querySelector("[data-person-awards-wrap]");
        const awardsEl = modalEl.querySelector("[data-person-awards]");
        const creditsWrap = modalEl.querySelector("[data-person-credits-wrap]");
        const creditsEl = modalEl.querySelector("[data-person-credits]");

        name.textContent = data.name || "未命名人物";
        if (data.portrait_url) {
            portrait.src = data.portrait_url;
            portrait.alt = `${data.name || ""}肖像`;
            portrait.classList.remove("d-none");
            fallback.classList.add("d-none");
            portrait.onerror = () => {
                portrait.classList.add("d-none");
                fallback.classList.remove("d-none");
            };
        } else {
            portrait.removeAttribute("src");
            portrait.classList.add("d-none");
            fallback.classList.remove("d-none");
        }

        if (data.secondary_name) {
            secondary.textContent = data.secondary_name;
            secondary.classList.remove("d-none");
        } else {
            secondary.textContent = "";
            secondary.classList.add("d-none");
        }

        const metaParts = [data.department, data.birth_label].filter(Boolean);
        if (metaParts.length) {
            meta.textContent = metaParts.join(" · ");
            meta.classList.remove("d-none");
        } else {
            meta.textContent = "";
            meta.classList.add("d-none");
        }

        overview.textContent = data.overview || "暂无人物简介。";
        bindOverview(overview, overviewToggle);

        const extLinks = Array.isArray(data.external_links) ? data.external_links : [];
        links.innerHTML = extLinks.map(link => `
            <a class="tv-preview-extlink" href="${escapeHtml(link.url)}" target="_blank" rel="noopener noreferrer">
                ${escapeHtml(link.label)}${iconSvg("external-link", "")}
            </a>
        `).join("");

        if (Array.isArray(data.awards) && data.awards.length) {
            awardsEl.innerHTML = data.awards.map(honor => {
                const wordmark = honor.logo_kind === "wordmark" ? " tv-preview-award-logo--wordmark" : "";
                return `<li>
                    <a class="tv-preview-award-item" href="${escapeHtml(honor.href)}">
                        ${honor.logo_url ? `<span class="tv-preview-award-logo tv-award-emblem${wordmark}" style="--emblem: url('${escapeHtml(honor.logo_url)}')" aria-hidden="true"></span>` : ""}
                        <span class="tv-preview-award-copy">
                            <span>${escapeHtml(honor.award_short || honor.award_name)} · ${escapeHtml(honor.edition_label)}</span>
                            <span class="text-body-secondary">${escapeHtml(honor.category)}${honor.title ? ` · ${escapeHtml(honor.title)}` : ""}</span>
                        </span>
                    </a>
                </li>`;
            }).join("");
            awardsWrap.classList.remove("d-none");
        } else {
            awardsEl.innerHTML = "";
            awardsWrap.classList.add("d-none");
        }

        if (Array.isArray(data.credits) && data.credits.length) {
            creditsEl.innerHTML = data.credits.map(credit => {
                const badge = credit.in_library ? `<span class="tv-preview-credit-lib">已入库</span>` : "";
                const poster = credit.poster_url
                    ? `<img class="media-cover" src="${escapeHtml(credit.poster_url)}" alt="${escapeHtml(credit.title)}海报" width="185" height="278" loading="lazy" referrerpolicy="no-referrer" data-media-image>`
                    : "";
                const inner = `
                    <span class="poster-frame squircle-card ratio ratio-poster d-block overflow-hidden bg-body-tertiary shadow-sm" data-tilt-card>
                        <span class="tv-poster-inner">
                            ${poster}
                            <span class="image-fallback position-absolute top-0 start-0 w-100 h-100 align-items-center justify-content-center fs-2 text-body-secondary${credit.poster_url ? " d-none" : ""}" aria-hidden="true">${iconSvg(credit.media_type === "movie" ? "film" : "tv", "")}</span>
                            ${badge}
                        </span>
                    </span>
                    <span class="d-block pt-2">
                        <span class="d-block text-truncate fw-semibold">${escapeHtml(credit.title)}</span>
                        <span class="d-block small text-body-secondary text-truncate">${escapeHtml([credit.year, credit.role].filter(Boolean).join(" · "))}</span>
                    </span>`;
                if (credit.in_library && credit.detail_url) {
                    return `<a class="tv-preview-credit poster-card" href="${escapeHtml(credit.detail_url)}" aria-label="查看库内作品《${escapeHtml(credit.title)}》详情">${inner}</a>`;
                }
                if (credit.preview_url) {
                    const kind = credit.media_type === "movie" ? "电影" : "剧集";
                    return `<button type="button" class="tv-preview-credit poster-card border-0 bg-transparent p-0 text-start" data-credit-preview="${escapeHtml(credit.preview_url)}" data-credit-title="${escapeHtml(credit.title)}" data-credit-media="${escapeHtml(credit.media_type || "tv")}" aria-label="预览${kind}《${escapeHtml(credit.title)}》">${inner}</button>`;
                }
                return `<div class="tv-preview-credit poster-card">${inner}</div>`;
            }).join("");
            creditsWrap.classList.remove("d-none");
            window.bindMediaFallback?.(creditsEl);
        } else {
            creditsEl.innerHTML = "";
            creditsWrap.classList.add("d-none");
        }
    }

    function showModal(trigger) {
        if (window.bootstrap?.Modal) {
            window.bootstrap.Modal.getOrCreateInstance(modalEl).show(trigger);
        }
    }

    async function openShow(payload, trigger, { keepPerson = false } = {}) {
        if (!payload) return;
        const seq = ++activeSeq;
        if (!keepPerson) personHistory = null;
        lastTrigger = trigger || lastTrigger;
        const needsEnrich = Boolean(payload.enrich_url && (
            !payload.overview || !payload.imdb_id || !payload.logo_url
            || (payload.media_type === "movie" ? !payload.runtime_label : !payload.seasons_count)
        ));
        titleShown = false;
        // 海报、片名和年份已经有了，先显示；只有简介和 logo 等补全
        setLoading(false);
        renderShow(payload, { pending: needsEnrich });
        showModal(trigger);
        if (needsEnrich) {
            try {
                const res = await fetch(payload.enrich_url, { headers: { Accept: "application/json" } });
                if (!res.ok) throw new Error();
                const body = await res.json();
                if (seq !== activeSeq) return;
                if (!body?.preview) throw new Error();
                renderShow({
                    ...payload,
                    ...body.preview,
                    logo_url: body.preview.logo_url || payload.logo_url,
                    backdrop_url: body.preview.backdrop_url || payload.backdrop_url,
                    overview: body.preview.overview || payload.overview,
                    genres: body.preview.genres?.length ? body.preview.genres : payload.genres,
                    category: payload.category || body.preview.category || "",
                    note: payload.note || body.preview.note || "",
                });
            } catch {
                if (seq === activeSeq) renderShow(payload);
            }
        }
    }

    window.openShowPreview = openShow;

    async function openPerson(payload, trigger) {
        if (!payload) return;
        const seq = ++activeSeq;
        personHistory = payload;
        lastTrigger = trigger || lastTrigger;
        setLoading(true);
        renderPerson({
            name: payload.name || "未命名人物",
            secondary_name: payload.english_name || "",
            portrait_url: payload.portrait_url || "",
            awards: [],
            credits: [],
            external_links: [],
        });
        showModal(trigger);
        if (!payload.preview_url) {
            setLoading(false);
            return;
        }
        try {
            const res = await fetch(payload.preview_url, { headers: { Accept: "application/json" } });
            if (!res.ok) throw new Error();
            const body = await res.json();
            if (seq !== activeSeq) return;
            if (!body?.person) {
                setLoading(false);
                return;
            }
            personHistory = body.person;
            renderPerson(body.person);
            setLoading(false);
        } catch {
            setLoading(false);
        }
    }

    async function openCreditPreview(url, title) {
        const seq = ++activeSeq;
        setLoading(true);
        try {
            const res = await fetch(url, { headers: { Accept: "application/json" } });
            if (!res.ok) throw new Error();
            const body = await res.json();
            if (seq !== activeSeq) return;
            if (!body?.preview) {
                setLoading(false);
                return;
            }
            renderShow({ title, ...body.preview });
            setLoading(false);
            lastCreditUrl = url;
            backBtn.focus({ preventScroll: true });
        } catch {
            setLoading(false);
        }
    }

    backBtn.addEventListener("click", () => {
        if (!personHistory) return;
        activeSeq += 1;
        renderPerson(personHistory);
        setLoading(false);
        // 返回按钮随即隐藏，焦点留在弹窗内，Esc 和 Tab 才能继续使用。
        const origin = [...modalEl.querySelectorAll("[data-credit-preview]")]
            .find(item => item.dataset.creditPreview === lastCreditUrl);
        (origin || modalEl).focus({ preventScroll: true });
    });

    modalEl.addEventListener("click", event => {
        const credit = event.target.closest("[data-credit-preview]");
        if (!credit) return;
        event.preventDefault();
        openCreditPreview(credit.dataset.creditPreview, credit.dataset.creditTitle || "");
    });

    document.addEventListener("click", event => {
        const personTrigger = event.target.closest("[data-tv-person]");
        if (personTrigger) {
            event.preventDefault();
            try {
                const payload = JSON.parse(personTrigger.dataset.tvPerson || "null");
                if (payload) openPerson(payload, personTrigger);
            } catch {}
            return;
        }
        const trigger = event.target.closest("[data-tv-preview]");
        if (!trigger) return;
        event.preventDefault();
        try {
            const payload = JSON.parse(trigger.dataset.tvPreview || "null");
            if (payload) openShow(payload, trigger);
        } catch {}
    });
})();
