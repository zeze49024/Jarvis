"""Run after npm run build in ui, using Python Playwright with Chromium."""
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from functools import partial
from pathlib import Path
from threading import Thread
from playwright.sync_api import sync_playwright


def verify(page, url, width, height):
    page.set_default_timeout(3000)
    page.add_init_script("window.Jarvis={postMessage:()=>{}}")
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
