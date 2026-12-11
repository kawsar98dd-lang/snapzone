import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {dashboardHtml} from '../src/admin-dashboard.mjs';
test('TGPostOne display names retain explicit non-production labels',()=>{
  const root=new URL('../../../android/app/src/',import.meta.url);
  for(const [variant,label] of Object.entries({main:'TGPostOne',debug:'TGPostOne — Test',staging:'TGPostOne — Staging',review:'TGPostOne — Review',ownerPilot:'TGPostOne — Pilot'})){
    const s=readFileSync(new URL(variant+'/res/values/strings.xml',root),'utf8');
    assert.ok(s.includes('<string name="app_name">'+label+'</string>'));
  }
  for(const path of ['main/java/com/nativeautoposter/pro/BrandNavigation.kt','main/java/com/nativeautoposter/pro/nativeengine/NativeEntry.kt'])assert.ok(readFileSync(new URL(path,root),'utf8').includes('Text("TGPostOne",'));
});
test('admin document branding only; existing same-origin asset paths retained',()=>{
  assert.ok(dashboardHtml.includes('<title>TGPostOne — Admin</title>'));
  assert.ok(dashboardHtml.includes('<strong>TGPostOne</strong>'));
  assert.ok(dashboardHtml.includes('TGPostOne · Owner-only control plane'));
  assert.ok(!dashboardHtml.includes('Native AutoPoster'));
  assert.ok(dashboardHtml.includes('/admin/assets/app.css'));
  assert.ok(dashboardHtml.includes('/admin/assets/app.js'));
});
