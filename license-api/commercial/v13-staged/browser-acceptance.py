"""Real Chromium mobile browser against loopback Worker/SQLite fixture; never production."""
import datetime, os, re, subprocess, time, urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright, expect
root=Path(__file__).resolve().parent
server=subprocess.Popen(["node",str(root/"browser-fixture.mjs")])
base="http://127.0.0.1:17385/admin/v2"
try:
    for _ in range(60):
        try:
            with urllib.request.urlopen(base,timeout=1) as r:
                if r.status==200: break
        except OSError: time.sleep(.25)
    else: raise RuntimeError("fixture not ready")
    with sync_playwright() as p:
        browser=p.chromium.launch(executable_path=os.environ.get("CHROMIUM_PATH") or None,args=["--no-sandbox"])
        page=browser.new_page(viewport={"width":360,"height":800},is_mobile=True,has_touch=True)
        errors=[]
        page.on("pageerror",lambda e:errors.append(str(e)))
        page.on("dialog",lambda d:d.accept())
        page.goto(base)
        page.on("response",lambda r: print("HTTP_FAILURE",r.status, r.url.split("?")[0]) if r.status>=400 else None)
        expect(page.locator("#project")).to_be_enabled()
        expect(page.locator("[data-metric=projects] strong")).to_have_text("0")
        def idle(): expect(page.locator("#project")).to_be_enabled()
        def create_project(pid):
            page.locator("summary[data-t=add]").click() if not page.locator("#register").is_visible() else None
            for name,value in {"projectId":pid,"label":"Project "+pid,"gmailLabel":pid+"@example.test","githubRepo":"fixture/"+pid,"operationalOrigin":"https://"+pid+".example.test","hostingLabel":"local fixture"}.items():
                page.locator("#register [name="+name+"]").fill(value)
            page.locator("#register button").click()
            idle()
            expect(page.locator("#project option[value="+pid+"]")).to_have_count(1)
        def select_project(pid):
            idle();page.locator("#project").select_option(pid);idle()
            expect(page.locator("#detail")).to_be_visible()
            expect(page.locator("#info")).to_contain_text("Project "+pid)
        def create_customer(name):
            if not page.locator("#customer").is_visible():page.locator("summary[data-t=newCustomer]").click()
            page.locator("#customer [name=label]").fill(name)
            page.locator("#customer [name=accountLimit]").select_option("5")
            page.locator("#customer [name=featureMask]").fill("31")
            expiry=(datetime.datetime.now()+datetime.timedelta(days=2)).strftime("%Y-%m-%dT%H:%M")
            page.locator("#customer [name=expiresAt]").fill(expiry)
            page.locator("#customer button").click();idle()
            expect(page.locator("#customers")).to_contain_text(name)
        for pid in ["one","two"]:create_project(pid)
        select_project("one");page.locator("#toggleProject").click();idle()
        create_customer("Customer Alpha")
        expect(page.locator("[data-metric=customers] strong")).to_have_text("1")
        page.locator("#customers [data-action=issue]").click();idle()
        expect(page.locator("#keyValue")).to_have_text(re.compile(r"^TGP-A2\.[A-Za-z0-9_-]{43} \|"))
        # Do not print or persist even synthetic activation key.
        page.locator("#hideKey").click();expect(page.locator("#keyValue")).to_have_text("")
        select_project("two");expect(page.locator("#customers")).not_to_contain_text("Customer Alpha")
        create_customer("Customer Beta");expect(page.locator("[data-metric=customers] strong")).to_have_text("2")
        select_project("one");expect(page.locator("#customers")).not_to_contain_text("Customer Beta")
        page.locator("#lang").click();expect(page.locator("h1")).to_have_text("Master license")
        expect(page.locator("#customers")).to_contain_text("Account limit")
        page.locator("#theme").click()
        expect(page.locator("html")).to_have_attribute("data-theme",re.compile("light|dark"))
        page.locator("#customers .record select").select_option("package")
        page.locator("#customers .record input").fill("10")
        page.locator("#customers [data-action=command]").click();idle()
        expect(page.locator("#customers .record")).to_contain_text("Account limit: 10")
        page.locator("#readReceipt").click();idle()
        expect(page.locator("#receiptResult")).to_contain_text("Change package")
        page.locator("summary[data-t=tracking]").click()
        page.locator("#loadLog").click();idle()
        expect(page.locator("#logs")).to_contain_text("Invalidated")
        page.locator("#lang").click();expect(page.locator("h1")).to_have_text("মাস্টার লাইসেন্স")
        expect(page.locator("#customers")).to_contain_text("প্যাকেজ সীমা")
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth+1"),"mobile horizontal overflow"
        assert not errors, "browser runtime errors"
        browser.close()
        print("V13_BROWSER_ACCEPTANCE_PASS_LOCAL_SQLITE")
finally:
    server.terminate()
    try:server.wait(timeout=5)
    except subprocess.TimeoutExpired:server.kill();server.wait()
