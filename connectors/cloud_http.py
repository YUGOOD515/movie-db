"""云网关的 HTTPS 连接池。每个调用独立持有会话状态，跨线程只复用传输层。"""

import requests


# Flask 请求线程可能只处理一次请求。urllib3 按目标和代理分池，连接归还后
# 可供下一线程使用。保留原有限速、超时与重试策略，不额外阻塞并发请求。
_https = requests.adapters.HTTPAdapter(pool_maxsize=24)


class Session(requests.Session):
    def get_adapter(self, url):
        # 共享适配器不挂到 self.adapters，关闭一次会话不会清空全局连接池。
        if url.lower().startswith("https://"):
            return _https
        return super().get_adapter(url)


def get(url, **kwargs):
    with Session() as session:
        return session.get(url, **kwargs)


def post(url, **kwargs):
    with Session() as session:
        return session.post(url, **kwargs)


def delete(url, **kwargs):
    with Session() as session:
        return session.delete(url, **kwargs)
