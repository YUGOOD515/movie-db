from urllib.parse import urlencode

from viewmodels.cards import build_poster_card


VALID_TYPES = {"all", "movie", "series"}
VALID_SORTS = {"added", "rating", "year", "name"}

GENRE_NAMES = {
    "Action": "动作", "Adventure": "冒险", "Animation": "动画", "Biography": "传记",
    "Comedy": "喜剧", "Crime": "犯罪", "Documentary": "纪录片", "Drama": "剧情",
    "Family": "家庭", "Fantasy": "奇幻", "History": "历史", "Horror": "恐怖",
    "Music": "音乐", "Musical": "歌舞", "Mystery": "悬疑", "Romance": "爱情",
    "Sci-Fi": "科幻", "Sport": "运动", "Thriller": "惊悚", "War": "战争", "Western": "西部",
}


def catalog_shelves(rows, section=None, value=None):
    """Build shelves and their drill-downs from the same title membership rules."""
    groups = {"genre": {}, "score": {}, "decade": {}}
    names = {"genre": "类型", "score": "IMDb 评分", "decade": "发行年代"}
    for row in rows:
        for genre in dict.fromkeys(part.strip() for part in (row.get("genres") or "").split(",")):
            if genre:
                groups["genre"].setdefault(genre, []).append(row)
        score = row.get("average_rating")
        if score is not None:
            groups["score"].setdefault(str(int(score)), []).append(row)
        year = row.get("start_year")
        if year:
            groups["decade"].setdefault(str(int(year) // 10 * 10), []).append(row)

    def label(key, token):
        if key == "genre":
            return GENRE_NAMES.get(token, token)
        return token + (" 分" if key == "score" else " 年代")

    if section and value is not None:
        return build_library_viewmodel(groups[section].get(value, []), title=label(section, value),
                                       description="", empty_message="暂无作品", show_rating=True)
    shelves = []
    for key, buckets in groups.items():
        if not buckets or (section and key != section):
            continue
        order = (sorted(buckets, key=lambda token: (-len(buckets[token]), token)) if key == "genre"
                 else sorted(buckets, key=int, reverse=True))
        cards = []
        used = set()
        for token in order:
            titles = buckets[token]
            # Keep the centre poster distinct across overlapping genres when possible.
            available = dict.fromkeys(row["poster_path"] for row in titles if row.get("poster_path"))
            posters = sorted(available, key=used.__contains__)[:3]
            used.update(posters)
            cards.append({"value": token, "label": label(key, token), "count": len(titles), "posters": posters,
                          "url": f"/shelves/{key}?" + urlencode({"value": token})})
        shelves.append({"title": names[key], "url": f"/shelves/{key}", "cards": cards})
    return {"title": names.get(section, "分类"), "shelves": shelves}


def build_genre_cards(rows: list[dict]) -> list[dict]:
    shelves = catalog_shelves(rows, "genre")["shelves"]
    return shelves[0]["cards"] if shelves else []


def build_decade_cards(rows: list[dict]) -> list[dict]:
    shelves = catalog_shelves(rows, "decade")["shelves"]
    return shelves[0]["cards"] if shelves else []


def parse_catalog_filters(arguments) -> dict:
    title_type = arguments.get("type", "all")
    if title_type == "tv":
        title_type = "series"
    if title_type not in VALID_TYPES:
        title_type = "all"

    try:
        year = int(arguments["year"]) if arguments.get("year") else None
    except (TypeError, ValueError):
        year = None
    try:
        decade = int(arguments["decade"]) if arguments.get("decade") else None
    except (TypeError, ValueError):
        decade = None
    if decade is not None and not (1800 <= decade <= 2100 and decade % 10 == 0):
        decade = None
    if year is not None:
        decade = None
    try:
        rating = float(arguments["rating"]) if arguments.get("rating") else None
    except (TypeError, ValueError):
        rating = None
    if rating is not None and not 0 <= rating <= 10:
        rating = None

    sort = arguments.get("sort", "added")
    if sort not in VALID_SORTS:
        sort = "added"
    return {
        "type": title_type,
        "genre": (arguments.get("genre") or "").strip() or None,
        "year": year,
        "decade": decade,
        "rating": rating,
        "language": (arguments.get("language") or "").strip() or None,
        "sort": sort,
    }


def build_catalog_options(raw: dict) -> dict:
    genres = set()
    years = set()
    decades = set()
    languages = set()
    for row in raw["rows"]:
        genres.update(
            genre.strip()
            for genre in (row.get("genres") or "").split(",")
            if genre.strip()
        )
        if row.get("start_year"):
            years.add(row["start_year"])
            decades.add(int(row["start_year"]) // 10 * 10)
        if row.get("original_language"):
            languages.add(row["original_language"])
    return {
        "genres": sorted(genres),
        "years": sorted(years, reverse=True),
        "decades": sorted(decades, reverse=True),
        "languages": sorted(languages),
    }


def build_catalog_viewmodel(
    rows: list[dict],
    options: dict,
    filters: dict,
) -> dict:
    return {
        "title": "类型筛选",
        "description": "按类型、类别、年份、评分与语言筛选本地影视库",
        "items": [build_poster_card(row, show_rating=True) for row in rows],
        "options": build_catalog_options(options),
        "genre_names": GENRE_NAMES,
        "filters": filters,
    }


def build_library_viewmodel(
    rows: list[dict],
    *,
    title: str,
    description: str,
    empty_message: str,
    show_rating: bool = False,
) -> dict:
    return {
        "title": title,
        "description": description,
        "empty_message": empty_message,
        "items": [
            build_poster_card(row, show_rating=show_rating) for row in rows
        ],
    }
