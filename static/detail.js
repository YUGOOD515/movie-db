// Detail page: clamped overviews and the series episode browser.
(() => {
    // Keep one copy of the synopsis; CSS clips it and expansion stays in the page flow.
    let overviewId = 0;
    function initOverviewClamp(wrap) {
        const text = wrap.querySelector("[data-detail-overview]");
        const toggle = wrap.querySelector("[data-detail-overview-toggle]");
        if (!text || !toggle) return;
        text.id = `detail-overview-${++overviewId}`;
        toggle.setAttribute("aria-controls", text.id);
        let expanded = false;
        const update = () => {
            if (!text.clientHeight) return;
            toggle.hidden = !expanded && text.scrollHeight <= text.clientHeight + 1;
        };
        const setExpanded = value => {
            expanded = value;
            text.classList.toggle("is-clamped", !value);
            toggle.setAttribute("aria-expanded", String(value));
            toggle.textContent = value ? "收起简介" : "展开简介";
            update();
        };
        toggle.addEventListener("click", () => setExpanded(!expanded));
        wrap.addEventListener("keydown", event => {
            if (event.key === "Escape" && expanded) {
                event.preventDefault();
                setExpanded(false);
                toggle.focus();
            }
        });
        setExpanded(false);
        new ResizeObserver(update).observe(text);
    }

    document.querySelectorAll("[data-detail-overview-wrap]").forEach(initOverviewClamp);

    // Episode cards drive the Hero; playback remains an explicit action.
    document.querySelectorAll("[data-episode-browser]").forEach((browser) => {
        const selectors = browser.querySelectorAll("[data-episode-target]");
        const seasonControls = browser.querySelectorAll("[data-season-target]");
        const seasonPanes = browser.querySelectorAll("[data-season-pane]");
        const seasonSummaries = browser.querySelectorAll("[data-season-summary]");
        const backdropStage = browser.querySelector("[data-backdrop-stage]");
        const backdropFallback = browser.querySelector(".detail-backdrop-fallback");

        const heroPanelsContainer = browser.querySelector("[data-episode-hero-panels]");
        const heroControlsContainer = browser.querySelector(".detail-episode-controls");
        const factsPanelsContainer = browser.querySelector("[data-episode-facts-panels]");

        // Series/episode info toggle in the hero area.
        const seriesToggle = browser.querySelector("[data-series-toggle]");
        if (seriesToggle) document.body.append(seriesToggle); // 与导航按钮同层，否则会被标题栏的压暗层和拖动区盖住
        const seriesPanel = browser.querySelector("[data-series-hero-panel]");
        let seriesMode = true;

        function applySeriesMode() {
            seriesPanel?.classList.toggle("hero-pane-hidden", !seriesMode);
            seriesPanel?.setAttribute("aria-hidden", String(!seriesMode));
            heroPanelsContainer?.classList.toggle("hero-pane-hidden", seriesMode);
            heroPanelsContainer?.setAttribute("aria-hidden", String(seriesMode));
            if (!seriesToggle) {
                return;
            }
            seriesToggle.setAttribute("aria-pressed", String(seriesMode));
            seriesToggle.title = seriesMode ? "查看本集信息" : "查看全剧信息";
            seriesToggle.querySelector("[data-series-toggle-icon-tv]")
                ?.classList.toggle("d-none", seriesMode);
            seriesToggle.querySelector("[data-series-toggle-icon-episode]")
                ?.classList.toggle("d-none", !seriesMode);
            if (seriesMode) {
                switchBackdrop(seriesPanel?.dataset.heroBackdropUrl || "", "from-right");
            } else {
                const activePanel = browser.querySelector(
                    "[data-episode-hero]:not(.d-none)",
                );
                switchBackdrop(
                    activePanel?.dataset.heroBackdropUrl || "",
                    "from-left",
                );
            }
        }

        seriesToggle?.addEventListener("click", () => {
            seriesMode = !seriesMode;
            applySeriesMode();
        });

        async function ensureEpisodePanels(episodeId, url) {
            if (browser.querySelector(`[data-episode-hero="${CSS.escape(episodeId)}"]`)) {
                return;
            }
            const response = await fetch(url);
            if (!response.ok) {
                throw new Error(`HTTP ${response.status}`);
            }
            const fragment = document.createElement("template");
            fragment.innerHTML = await response.text();
            const parts = [
                ["[data-episode-hero]", heroPanelsContainer],
                ["[data-episode-hero-control]", heroControlsContainer],
                ["[data-episode-facts]", factsPanelsContainer],
            ].map(([selector, container]) => [fragment.content.querySelector(selector), container]);
            if (parts.some(([panel, container]) => !panel || !container)
                || parts[0][0].dataset.episodeHero !== episodeId) {
                throw new Error("Invalid episode fragment");
            }
            // A second click can finish fetching the same episode first.
            if (browser.querySelector(`[data-episode-hero="${CSS.escape(episodeId)}"]`)) {
                return;
            }
            for (const [panel, container] of parts) {
                panel.hidden = true;
                panel.classList.add("d-none");
                container.appendChild(panel);
            }
            const overview = parts[0][0].querySelector("[data-detail-overview-wrap]");
            if (overview) {
                initOverviewClamp(overview);
            }
        }

        let currentSeasonNum = null;
        let currentEpisodeNum = null;

        const initialActivePanel = Array.from(
            browser.querySelectorAll("[data-episode-hero]"),
        ).find(
            (panel) => !panel.classList.contains("d-none") && !panel.hidden,
        ) || browser.querySelector("[data-episode-hero]");
        if (initialActivePanel) {
            currentSeasonNum = parseInt(initialActivePanel.dataset.seasonNumber, 10) || 0;
            currentEpisodeNum = parseInt(initialActivePanel.dataset.episodeNumber, 10) || 0;
        }

        // “保存原图”菜单跟随当前展示的全剧背景或单集剧照。
        const saveBackdrop = document.querySelector("[data-save-backdrop]");
        function syncSaveBackdrop(backdropUrl) {
            if (!saveBackdrop) {
                return;
            }
            saveBackdrop.classList.toggle("d-none", !backdropUrl);
            saveBackdrop.setAttribute("href", backdropUrl || "");
            const label = saveBackdrop.querySelector("[data-save-backdrop-label]");
            if (label) {
                label.textContent = seriesMode ? "全剧背景" : "本集剧照";
            }
        }

        // 快速选集时只展示最后一次选择。新图解码完成前保留旧图，避免黑帧。
        let backdropVersion = 0;
        async function switchBackdrop(backdropUrl, direction) {
            const version = ++backdropVersion;
            syncSaveBackdrop(backdropUrl);
            if (!backdropStage) return;
            const current = backdropStage.querySelector(".detail-backdrop--active");
            if (backdropUrl && current?.getAttribute("src") === backdropUrl && current.naturalWidth) return;

            const next = new Image();
            if (backdropUrl) {
                next.className = "detail-backdrop detail-backdrop--active";
                next.alt = "";
                next.width = 1920;
                next.height = 1080;
                next.setAttribute("data-detail-backdrop", "");
                next.src = backdropUrl;
                try {
                    await next.decode();
                } catch {
                    if (version !== backdropVersion) return;
                    backdropUrl = "";
                    syncSaveBackdrop("");
                }
            }
            if (version !== backdropVersion) return;
            backdropFallback?.classList.toggle("d-none", !!backdropUrl);
            backdropFallback?.classList.toggle("d-flex", !backdropUrl);
            if (!backdropUrl) {
                backdropStage.replaceChildren();
            } else if (!current || !next.animate || matchMedia("(prefers-reduced-motion: reduce)").matches) {
                backdropStage.replaceChildren(next);
            } else {
                current.getAnimations().forEach(animation => animation.cancel());
                current.classList.remove("detail-backdrop--active");
                backdropStage.replaceChildren(current, next);
                const offset = direction === "from-left" ? "-4%" : "4%";
                const fade = next.animate([
                    { opacity: 0, transform: `translateX(${offset}) scale(1.08)` },
                    { opacity: 1, transform: "none" },
                ], { duration: 360, easing: "cubic-bezier(.16, 1, .3, 1)" });
                fade.onfinish = () => current.remove();
            }
            backdropStage.dispatchEvent(new Event("media:backdrop", { bubbles: true }));
        }

        let selectionVersion = 0;
        async function selectEpisode(selector) {
            const version = ++selectionVersion;
            const targetKey = selector.dataset.episodeTarget;
            selector.setAttribute("aria-busy", "true");
            try {
                await ensureEpisodePanels(targetKey, selector.dataset.panelUrl);
            } catch {
                if (version === selectionVersion) {
                    window.showAppToast?.("单集信息加载失败，请重试。", "danger");
                }
                return;
            } finally {
                selector.removeAttribute("aria-busy");
            }
            if (version !== selectionVersion) {
                return;
            }

            const target = browser.querySelector(
                `[data-episode-hero="${CSS.escape(targetKey)}"]`,
            );
            if (!target) {
                return;
            }

            browser.querySelectorAll("[data-episode-hero]").forEach((panel) => {
                const isSelected = panel === target;
                panel.hidden = !isSelected;
                panel.classList.toggle("d-none", !isSelected);
            });
            browser.querySelectorAll("[data-episode-hero-control]").forEach((control) => {
                const isSelected = control.dataset.episodeHeroControl === targetKey;
                control.hidden = !isSelected;
                control.classList.toggle("d-none", !isSelected);
            });
            browser.querySelectorAll("[data-episode-facts]").forEach((panel) => {
                const isSelected = panel.dataset.episodeFacts === targetKey;
                panel.hidden = !isSelected;
                panel.classList.toggle("d-none", !isSelected);
            });

            selectors.forEach((item) => {
                const isSelected = item === selector;
                item.setAttribute("aria-pressed", String(isSelected));
                item.closest("[data-episode-card]")?.classList.toggle(
                    "active",
                    isSelected,
                );
            });

            const seasonPane = selector.closest("[data-season-pane]");
            if (seasonPane) {
                seasonPane.dataset.selectedEpisode = targetKey;
            }

            const newSeasonNum = parseInt(target.dataset.seasonNumber, 10) || 0;
            const newEpisodeNum = parseInt(target.dataset.episodeNumber, 10) || 0;

            let direction = "from-right";
            if (currentSeasonNum !== null && currentEpisodeNum !== null) {
                const currentScore = currentSeasonNum * 10000 + currentEpisodeNum;
                const newScore = newSeasonNum * 10000 + newEpisodeNum;
                if (newScore < currentScore) {
                    direction = "from-left";
                } else if (newScore > currentScore) {
                    direction = "from-right";
                }
            }

            currentSeasonNum = newSeasonNum;
            currentEpisodeNum = newEpisodeNum;

            const backdropUrl = target.dataset.heroBackdropUrl;
            if (seriesMode) {
                seriesMode = false;
                applySeriesMode();
            } else {
                switchBackdrop(backdropUrl, direction);
            }

            target.dispatchEvent(new Event("detail:shown"));
        }

        selectors.forEach((selector) => {
            selector.addEventListener("click", () => selectEpisode(selector));
        });

        seasonControls.forEach((control) => {
            control.addEventListener("click", () => {
                const targetId = control.dataset.seasonTarget;
                const targetPane = targetId
                    ? document.getElementById(targetId)
                    : null;
                if (!targetPane || !browser.contains(targetPane)) {
                    return;
                }

                seasonPanes.forEach((pane) => {
                    const isSelected = pane === targetPane;
                    pane.hidden = !isSelected;
                    pane.classList.toggle("d-none", !isSelected);
                });
                seasonControls.forEach((item) => {
                    const isSelected = item === control;
                    item.classList.toggle("active", isSelected);
                    item.setAttribute("aria-pressed", String(isSelected));
                    item.setAttribute("aria-selected", String(isSelected));
                });
                seasonSummaries.forEach((summary) => {
                    const isSelected = summary.dataset.seasonSummary
                        === control.dataset.seasonKey;
                    summary.hidden = !isSelected;
                    summary.classList.toggle("d-none", !isSelected);
                });

                const preferredKey = targetPane.dataset.selectedEpisode;
                const targetSelector = Array.from(
                    targetPane.querySelectorAll("[data-episode-target]"),
                ).find((item) => item.dataset.episodeTarget === preferredKey)
                    || targetPane.querySelector("[data-episode-target]");
                if (targetSelector) {
                    selectEpisode(targetSelector);
                }
            });
        });
    });
})();
