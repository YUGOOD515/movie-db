// Only the Android runtime includes this file. Native Back asks the active page first.
(() => {
    window.dismissMovieDBOverlay = () => {
        const dialog = document.querySelector('dialog[open]');
        if (dialog) {
            dialog.close();
            return true;
        }
        const dropdown = document.querySelector('[data-bs-toggle="dropdown"].show');
        if (dropdown) {
            bootstrap.Dropdown.getInstance(dropdown)?.hide();
            return true;
        }
        const modal = document.querySelector('.modal.show');
        if (modal) {
            bootstrap.Modal.getInstance(modal)?.hide();
            return true;
        }
        const panel = document.querySelector('.offcanvas.show, .offcanvas-lg.show');
        if (panel) {
            bootstrap.Offcanvas.getInstance(panel)?.hide();
            return true;
        }
        const tasks = document.querySelector('[data-task-orb][aria-expanded="true"]');
        if (tasks) {
            tasks.click();
            return true;
        }
        const previous = document.querySelector('[data-onboard]:not([data-at="welcome"], [data-at="finale"]) [data-setup-back]');
        if (previous) previous.click();
        return Boolean(previous);
    };

    document.querySelector('[data-phone-back]')?.addEventListener('click', event => {
        if (window.dismissMovieDBOverlay()) event.preventDefault();
        else if (history.length > 1) {
            event.preventDefault();
            history.back();
        }
    });

    const nav = document.querySelector('.phone-nav');
    const covers = document.querySelectorAll('.library-cover');
    if (covers.length) {
        // Local artwork is visible immediately. Only fetch portraits near the viewport.
        const observer = new IntersectionObserver(entries => {
            for (const entry of entries) {
                if (!entry.isIntersecting) continue;
                observer.unobserve(entry.target);
                const image = entry.target.querySelector('[data-portrait]');
                if (!image) continue;
                image.onload = () => {
                    image.hidden = false;
                    entry.target.querySelector('.cover-image:not(.cover-portrait)')?.remove();
                };
                image.src = image.dataset.portrait;
            }
        }, {root: document.querySelector('.cover-rail'), rootMargin: '0px 80px'});
        for (const cover of covers) {
            const fallback = cover.querySelector('[data-print-fallback]');
            if (fallback) {
                const usePoster = () => {
                    fallback.classList.remove('d-none');
                    fallback.classList.add('cover-printed');
                    fallback.src = fallback.dataset.printFallback;
                };
                if (fallback.complete && !fallback.naturalWidth) usePoster();
                else fallback.addEventListener('error', usePoster, {once: true});
            }
            observer.observe(cover);
        }
    }
    if (nav) {
        // Ignore small direction changes. Only switch sizes after sustained movement.
        let anchor = scrollY;
        let compact = false;
        function resizeDock(next) {
            anchor = scrollY;
            if (next === compact) return;
            compact = next;
            nav.classList.toggle('is-compact', compact);
        }
        const more = nav.querySelector('.phone-more');
        let menuOpen = false;
        more.addEventListener('show.bs.dropdown', () => { menuOpen = true; });
        more.addEventListener('hidden.bs.dropdown', () => {
            menuOpen = false;
            anchor = scrollY;
        });
        addEventListener('scroll', () => {
            if (menuOpen) return;
            const y = Math.max(0, scrollY);
            if (compact) {
                anchor = Math.max(anchor, y);
                if (y < 32 || anchor - y >= 28) resizeDock(false);
            } else {
                anchor = Math.min(anchor, y);
                if (y >= 96 && y - anchor >= 64) resizeDock(true);
            }
        }, {passive: true});
        nav.addEventListener('focusin', event => {
            if (event.target.matches(':focus-visible') && !menuOpen) resizeDock(false);
        });
    }

    const catalog = document.querySelector('#phone-catalog');
    if (catalog) {
        catalog.addEventListener('change', event => {
            if (event.target.name === 'type') catalog.requestSubmit();
        });
        // Dismissing the sheet discards unsubmitted selections.
        document.querySelector('#phone-filters').addEventListener('hidden.bs.offcanvas', () => catalog.reset());
    }

    const series = document.querySelector('[data-episode-browser]');
    if (series) {
        const label = series.querySelector('.selected-episode-label');
        const summary = series.querySelector('.title-summary');
        const toggle = series.querySelector('[data-series-toggle]');
        function showSelection() {
            const panel = series.querySelector('[data-episode-hero]:not([hidden])');
            const episodeMode = panel && toggle?.getAttribute('aria-pressed') === 'false';
            if (episodeMode) {
                const number = panel.querySelector('.detail-episode-index').textContent;
                label.textContent = number + '　' + panel.querySelector('h2').textContent;
            }
            label.hidden = !episodeMode;
            summary.classList.toggle('d-none', Boolean(episodeMode));
        }
        function revealCard() {
            const season = series.querySelector('.season-pill-btn.active');
            if (season) {
                const strip = season.parentElement;
                const start = season.getBoundingClientRect().left - strip.getBoundingClientRect().left;
                if (start < 0 || start + season.offsetWidth > strip.clientWidth) {
                    strip.scrollLeft += start - (strip.clientWidth - season.offsetWidth) / 2;
                }
            }
            const card = series.querySelector('.season-pane:not([hidden]) .episode-card.active');
            if (!card) return;
            const rail = card.closest('.episode-rail');
            const bounds = card.getBoundingClientRect();
            if (bounds.left < 0 || bounds.right > rail.clientWidth) {
                rail.scrollLeft += bounds.left - (rail.clientWidth - bounds.width) / 2;
            }
        }
        toggle?.addEventListener('click', showSelection);
        series.addEventListener('detail:shown', () => {
            showSelection();
            revealCard();
        }, true);
        revealCard();
    }

    const revealTab = tab => tab?.scrollIntoView({block: 'nearest', inline: 'nearest'});
    revealTab(document.querySelector('nav.genre-pills [aria-current], .settings-nav .active'));
    document.querySelector('.settings-nav')?.addEventListener('click', event => {
        revealTab(event.target.closest('[data-tab]'));
    });

    // site.js has applied the new theme by the time this deferred listener runs.
    document.querySelector('#theme-toggle')?.addEventListener('click', async () => {
        const theme = document.documentElement.dataset.bsTheme;
        try {
            const response = await fetch('/android/theme', {
                method: 'POST', body: new URLSearchParams({theme}), keepalive: true,
            });
            if (!response.ok) throw new Error();
        } catch {
            window.showAppToast?.('未能保存主题，请重试。', 'warning');
        }
    });

    // Don't restore an open menu or scroll lock from the WebView back/forward cache.
    addEventListener('pageshow', event => {
        if (event.persisted && document.querySelector('.phone-sheet.show, .phone-more.show')) window.dismissMovieDBOverlay();
        // WebView can restore the last tapped radio after pageshow, even on
        // a history entry whose URL contains a different media type.
        if (catalog) setTimeout(() => catalog.reset(), 0);
    });
})();
