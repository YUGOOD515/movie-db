"""沉浸式海报墙：读取全库拥有横版背景图的电影与剧集及其多平台评分。"""

from sqlite3 import Connection

from queries._shared import dictionaries


def get_showcase_titles(db: Connection) -> list[dict]:
    """返回全库所有带有横版背景图的作品，供沉浸式海报墙全库循环展示。"""
    rows = db.execute(
        """
        SELECT title.title_id,
               title.title_type,
               title.display_title,
               title.start_year,
               title.end_year,
               title.average_rating,
               title.num_votes,
               title.douban_id,
               title.douban_rating,
               title.douban_votes,
               title.rt_critics_score,
               title.rt_critics_votes,
               title.rt_audience_score,
               title.rt_audience_votes,
               title.metacritic_score,
               title.metacritic_votes,
               title.letterboxd_score,
               title.letterboxd_votes,
               title.trakt_score,
               title.trakt_votes,
               title.roger_ebert_rating,
               (SELECT artwork.local_path
                  FROM title_artwork AS artwork
                 WHERE artwork.title_id = title.title_id
                   AND artwork.artwork_type = 'landscape_poster'
                 ORDER BY artwork.position
                 LIMIT 1) AS backdrop_path,
               (SELECT artwork.local_path
                  FROM title_artwork AS artwork
                 WHERE artwork.title_id = title.title_id
                   AND artwork.artwork_type = 'logo'
                 ORDER BY artwork.position
                 LIMIT 1) AS logo_path
          FROM title_basic AS title
         WHERE title.title_type IN ('movie', 'series')
           AND EXISTS (
               SELECT 1
                 FROM title_artwork AS artwork
                WHERE artwork.title_id = title.title_id
                  AND artwork.artwork_type = 'landscape_poster'
                  AND artwork.local_path IS NOT NULL
                  AND artwork.local_path != ''
           )
         ORDER BY title.added_at DESC,
                  title.updated_at DESC,
                  title.display_title COLLATE NOCASE
        """
    )
    return dictionaries(rows)
