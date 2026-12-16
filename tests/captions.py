"""Run after npm run build in ui, using Python Playwright with Chromium."""
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from functools import partial
from pathlib import Path
from threading import Thread
from playwright.sync_api import sync_playwright


def verify(page, url, width, height):
    page.set_default_timeout(3000)
    page.add_init_script("window.sent=[];window.Jarvis={postMessage:v=>sent.push(JSON.parse(v).action)}")
    page.goto(url)
    page.wait_for_function("typeof Jarvis.onmessage==='function'")

    def emit(**data):
        page.evaluate("m=>Jarvis.onmessage({data:JSON.stringify(m)})", data)

    def snapshot(key, text):
        emit(line=dict(id=key, text=text, you=key.startswith("u")))

    emit(phase="live", insets=[42, 0, 20, 0], serial=1)
    text = "第一行\n" + "这是持续说话时的实时字幕。" * 110 + "a" * 250 + "\n最后一行"
    snapshot("u1", text[:180])
    snapshot("u1", text)
    box = page.locator(".conversation")
    assert box.locator("p").all_text_contents() == [text]
    assert box.evaluate("e=>e.scrollHeight>e.clientHeight && e.scrollWidth<=e.clientWidth")
    assert box.evaluate("e=>e.scrollHeight-e.clientHeight-e.scrollTop<2")
    assert box.locator("p").evaluate("e=>e.scrollHeight<=e.clientHeight+1")
    box.evaluate("e=>e.scrollTop=0")
    page.locator(".latest").wait_for()
    jump = page.locator(".latest").bounding_box()
    assert jump["y"] + jump["height"] <= box.bounding_box()["y"] + 1
    snapshot("a1", text)
    snapshot("u1", text+"。")
    assert box.locator("p").all_text_contents() == [text+"。", text]
    assert box.evaluate("e=>e.scrollTop===0")
    page.locator(".latest").click()
    assert box.evaluate("e=>e.scrollHeight-e.clientHeight-e.scrollTop<2")
    assert box.bounding_box()["y"] + box.bounding_box()["height"] <= page.locator(".dock").bounding_box()["y"]
    assert page.locator(".hang").bounding_box()["y"] + 48 <= height-20
    page.locator('[aria-label="关闭字幕"]').click()
    snapshot("a2", text)
    assert box.count() == 0
    page.locator('[aria-label="显示字幕"]').click()
    assert box.count() == 0
    snapshot("u3", text)
    emit(phase="idle")
    assert box.count() == 0
    emit(phase="waiting", serial=2, configured=True, seconds=32)
    assert "正在重连" in page.locator("h1").inner_text()
    emit(phase="restoring", attempt=2)
    assert "2 / 3" in page.locator(".intro").inner_text()
    emit(phase="live", serial=1)
    assert "正在重连" in page.locator("h1").inner_text()
    page.locator(".hang").click()
    assert page.evaluate("sent.at(-1)") == "endCall"
    card = dict(reason="", seconds=32, mode="语音", copyable=False)
    emit(phase="closing", summary=card)
    report = page.locator(".report")
    assert "等待服务端回执" in report.inner_text()
    copy = page.get_by_text("复制字幕", exact=True).first
    assert page.locator(".result-actions button").first.is_disabled()
    card.update(copyable=True, usage=dict(partial=True, audio=6500, video=0))
    emit(phase="idle", summary=card)
    assert "部分用量" in report.inner_text() and "00:06" in report.inner_text()
    assert "copyTranscript" not in page.evaluate("sent")
    copy.click()
    assert page.evaluate("sent.at(-1)") == "copyTranscript"
    page.locator(".result-actions button").last.click()
    assert report.count() == 0
    assert page.evaluate("sent.at(-1)") == "dismissSummary"
    card.update(reason="原会话已失效")
    emit(phase="idle", summary=card)
    assert "不会延续" in report.inner_text()
    assert "startCall" not in page.evaluate("sent")

    page.locator(".retry").click()
    assert page.evaluate("sent.at(-1)") == "startCall"
    print("PASS", width, height)


assets = Path(__file__).resolve().parents[1] / "android/app/src/main/assets"
with ThreadingHTTPServer(("127.0.0.1", 0), partial(SimpleHTTPRequestHandler, directory=assets)) as server:
    Thread(target=server.serve_forever, daemon=True).start()
    with sync_playwright() as p:
        browser = p.chromium.launch(args=["--disable-webgl"])
        for width, height in [(373, 812), (320, 640), (812, 373)]:
            page = browser.new_page(viewport=dict(width=width, height=height))
            verify(page, f"http://127.0.0.1:{server.server_port}", width, height)
            page.close()
        browser.close()
    server.shutdown()
