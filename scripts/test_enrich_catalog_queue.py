import unittest

from scripts.enrich_catalog_queue import (
    normalize_artwork_url,
    parse_duration_text,
    parse_server_rs_next_response,
    parse_ytm_next_response,
)


class EnrichCatalogQueueTest(unittest.TestCase):
    def test_normalize_artwork_url_rewrites_hqdefault_to_mqdefault(self):
        self.assertEqual(
            normalize_artwork_url("http://i.ytimg.com/vi/abc12345678/hqdefault.jpg?sqp=-oaymw"),
            "https://i.ytimg.com/vi/abc12345678/mqdefault.jpg",
        )
        self.assertEqual(
            normalize_artwork_url("https://yt3.googleusercontent.com/abc=w544-h544-l90-rj"),
            "https://yt3.googleusercontent.com/abc=w544-h544-l90-rj",
        )

    def test_parse_duration_text(self):
        self.assertEqual(parse_duration_text("3:34"), 214)
        self.assertEqual(parse_duration_text("1:02:03"), 3723)
        self.assertIsNone(parse_duration_text("LIVE"))

    def test_parse_ytm_next_response(self):
        payload = {
            "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                    "tabbedRenderer": {
                        "watchNextTabbedResultsRenderer": {
                            "tabs": [{
                                "tabRenderer": {
                                    "content": {
                                        "musicQueueRenderer": {
                                            "content": {
                                                "playlistPanelRenderer": {
                                                    "contents": [{
                                                        "playlistPanelVideoRenderer": {
                                                            "videoId": "CKamNm4y3OU",
                                                            "title": {"runs": [{"text": "Tutor"}]},
                                                            "shortBylineText": {"runs": [{"text": "Cheema Y & Gur Sidhu"}]},
                                                            "lengthText": {"runs": [{"text": "3:34"}]},
                                                            "thumbnail": {"thumbnails": [{"url": "https://i.ytimg.com/vi/CKamNm4y3OU/hqdefault.jpg"}]},
                                                        }
                                                    }]
                                                }
                                            }
                                        }
                                    }
                                }
                            }]
                        }
                    }
                }
            }
        }
        parsed = parse_ytm_next_response("yt:CKamNm4y3OU", "CKamNm4y3OU", payload)
        self.assertIsNotNone(parsed)
        assert parsed is not None
        self.assertEqual(parsed.title, "Tutor")
        self.assertEqual(parsed.artist, "Cheema Y & Gur Sidhu")
        self.assertEqual(parsed.duration_sec, 214)
        self.assertEqual(parsed.thumb_url, "https://i.ytimg.com/vi/CKamNm4y3OU/mqdefault.jpg")

    def test_parse_server_rs_next_response(self):
        payload = {
            "tracks": [{
                "videoId": "CKamNm4y3OU",
                "title": "Tutor",
                "artists": [{"name": "Cheema Y"}],
                "album": {"name": "Single"},
                "duration_seconds": 214,
                "thumbnails": [{"url": "https://yt3.googleusercontent.com/art=w544-h544-l90-rj"}],
            }]
        }
        parsed = parse_server_rs_next_response("yt:CKamNm4y3OU", "CKamNm4y3OU", payload)
        self.assertIsNotNone(parsed)
        assert parsed is not None
        self.assertEqual(parsed.album, "Single")
        self.assertEqual(parsed.source, "server-rs")


if __name__ == "__main__":
    unittest.main()
