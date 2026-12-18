"""Resolve only a QR image returned by a running drive login."""
import base64
from urllib.parse import urlsplit

import requests

from connectors import throttle

LIMIT = 1024 * 1024


def encoded_image(source):
    if source.startswith("data:image/") and ";base64," in source:
        encoded = source.split(";base64,", 1)[1]
        if len(encoded) <= 4 * (LIMIT + 2) // 3:
            return encoded
    elif source.startswith("https://") and urlsplit(source).hostname:
        def download():
            with requests.get(source, timeout=10, stream=True, allow_redirects=False) as response:
                if response.status_code != 200:
                    return None
                data = bytearray()
                for block in response.iter_content(16384):
                    data.extend(block)
                    if len(data) > LIMIT:
                        return None
                return base64.b64encode(data).decode("ascii")

        try:
            image = throttle.call("drive", download)
            if image:
                return image
        except (requests.RequestException, throttle.RateLimitError, ValueError):
            pass
    raise ValueError("无法保存这张二维码，请截图后从相册扫码。")
