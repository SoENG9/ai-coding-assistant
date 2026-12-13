package com.minillama

/**
 * [v11.0] iappyxOS 兼容桥接规范（精简版）。
 *
 * iappyxOS 是一个端侧「HTML → 真 APK」容器：平台把 window.iappyx 桥接对象注入 WebView，
 * HTML 通过它访问摄像头、定位、存储等设备能力，再由容器签名安装成独立 APK。
 * 本项目不做 Flutter 容器的完整移植，只做两件可落地的事：
 *   1. 把桥接规范的关键约束注入 Web 模式提示词，让本地模型生成的 HTML「符合 iappyxOS 契约」；
 *   2. 在本 App 内提供 WebView 预览（内置同构 JS 桥接）与端侧 html2apk 打包。
 *
 * 设计原则：规范必须精简。2.6B 模型的 n_ctx_train 只有约 2048，规范太长会吃掉生成空间，
 * 导致 HTML 写到一半就撞上下文上限。这里只保留最常用的 ~20 个 API 与铁律。
 */
object IappyxSpec {

    /**
     * 预览桥接注入脚本：把原生暴露的 window.AndroidBridge 包装成兼容 iappyxOS 的 window.iappyx 对象。
     * 这样符合规范生成的 HTML 无需改动即可在 App 内预览运行。
     */
    val BRIDGE_SHIM: String = """
(function(){
  if (window.iappyx) return;
  var N = window.AndroidBridge;
  function ok(fn){ try { return fn(); } catch(e){ return null; } }
  var cbStore = (window._cb = window._cb || {});
  function invokeCb(id,json){ var f = cbStore[id]; if(f){ try{ f(JSON.parse(json)); }catch(e){} delete cbStore[id]; } }
  window.__iappyxFireCb = invokeCb;
  var iappyx = {
    save: function(k,v){ return ok(function(){ return N.save(String(k),String(v)); }); },
    load: function(k){ return ok(function(){ return N.load(String(k)); }); },
    remove: function(k){ return ok(function(){ N.remove(String(k)); }); },
    toast: function(t){ ok(function(){ N.toast(String(t)); }); },
    vibrate: function(ms){ ok(function(){ N.vibrate(parseInt(ms)||100); }); },
    share: function(t){ ok(function(){ N.share(String(t)); }); },
    storage: {
      saveFile: function(n,c){ return ok(function(){ return N.saveFile(String(n),String(c)); }); },
      loadFile: function(n){ return ok(function(){ return N.loadFile(String(n)); }); },
      deleteFile: function(n){ return ok(function(){ return N.deleteFile(String(n)); }); },
      listFiles: function(){ return ok(function(){ return N.listFiles(); }); },
      clear: function(){ ok(function(){ N.clearFiles(); }); }
    },
    clipboard: {
      write: function(t){ ok(function(){ N.clipboardWrite(String(t)); }); },
      read: function(){ return ok(function(){ return N.clipboardRead(); }); }
    },
    device: { info: function(){ return ok(function(){ return N.deviceInfo(); }); } },
    notification: { notify: function(t,b){ ok(function(){ N.notify(String(t),String(b)); }); } },
    camera: { takePhoto: function(id){ ok(function(){ N.cameraTakePhoto(String(id)); }); } },
    location: { getPosition: function(id){ ok(function(){ N.locationGetPosition(String(id)); }); } },
    http: { request: function(js,id){ ok(function(){ N.httpRequest(String(js),String(id)); }); } }
  };
  window.iappyx = iappyx;
})();
""".trimIndent()
}
