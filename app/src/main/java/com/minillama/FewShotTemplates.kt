package com.minillama

/**
 * [v12.8] Few-Shot 动态注入：按当前开发模式，在用户 Prompt 最前面垫入一段
 * 「黄金代码模板」。1.5B / 3B 小模型先看一段完整、可编译、闭合的规范范例，
 * 再按范例结构完成用户真实需求，显著提升一次通过率、降低串台与半截代码概率。
 *
 * 注入格式（用户指定，严格遵循）：
 *   请参考以下代码规范格式输出：
 *   {对应的模板}
 *   请按照上述规范，完成以下需求：{用户输入}。
 *
 * 模板设计约束：
 *   ① 完整闭合：import + 类/文件 + 方法体 + 闭合围栏，杜绝半截代码；
 *   ② 常规应用范例（记事本类），绝不出现 SurfaceView/GameView/Snake 等游戏词，
 *      避免小模型照抄出贪吃蛇；
 *   ③ 不含 `$` 与占位符，避免 Kotlin 字符串插值冲突，也不给 TODO 空壳；
 *   ④ 刻意精炼（每份 ~1.2K 字符），控制 prefill 成本——真机日志曾出现
 *      attempt 生成 57 分钟的上下文膨胀问题，模板越短越稳。
 */
object FewShotTemplates {


    /** Web 模式：单文件 HTML（iappyxOS 兼容：深色主题 + 内联 CSS/JS + 真实交互）黄金模板 */
    private val WEB_GOLDEN = """文件：index.html
```html
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>记事本</title>
<style>
  body{background:#0d0d1a;color:#eaeaea;font-family:sans-serif;margin:16px}
  .card{background:#1a1a2e;border-radius:12px;padding:16px;margin-bottom:12px}
  input,button{font-size:16px;padding:10px;min-height:44px;border-radius:8px}
  button{background:#4FC3F7;color:#000;border:0}
</style>
</head>
<body>
<div class="card">
  <input id="inp" placeholder="输入内容">
  <button id="add">添加</button>
  <ul id="list"></ul>
</div>
<script>
(function(){
  var inp=document.getElementById('inp');
  var list=document.getElementById('list');
  document.getElementById('add').onclick=function(){
    var v=inp.value.trim();
    if(!v)return;
    var li=document.createElement('li');
    li.textContent=v;
    list.appendChild(li);
    inp.value='';
  };
})();
</script>
</body>
</html>
```""".trim()



    /** Kotlin 端侧编译模式：符合端侧 kotlinc+D8 真编译契约的 MainActivity 黄金模板（纯代码 UI，无 R） */
    private val KOTLIN_GOLDEN = """文件：MainActivity.kt
```kotlin
package com.example.webapp

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        val input = EditText(this)
        input.hint = "请输入内容"
        val btn = Button(this)
        btn.text = "确定"
        val result = TextView(this)
        root.addView(input)
        root.addView(btn)
        root.addView(result)
        setContentView(root)
        btn.setOnClickListener {
            val text = input.text.toString()
            if (text.isNotBlank()) {
                result.text = "你输入了：" + text
            }
        }
    }
}
```""".trim()

    /** 按模式返回黄金模板；聊天模式无代码模板，返回 null */
    fun goldenFor(mode: DevMode): String? = when (mode) {
        DevMode.WEB            -> WEB_GOLDEN
        DevMode.KOTLIN         -> KOTLIN_GOLDEN
        DevMode.CHAT           -> null
    }

    /**
     * [v12.18.7] 黄金模板并入 System Prompt 的段落。
     * 原方案 wrap() 把模板垫在**每条用户消息**前——分步 2~4 步各自重复 prefill 一整份
     * ~350 token 的范例，首字时间成倍拉长（真机日志 KT_FEWSHOT wrappedLen=2079）。
     * 移入 System Prompt 后只在会话开始 prefill 一次，后续每步增量只剩本步指令；
     * 模型每轮仍能看到范例（它常驻 KV 前缀），输出质量不受影响。
     */
    fun goldenSystemSection(mode: DevMode): String {
        val golden = goldenFor(mode) ?: return ""
        return "\n\n【输出范例】只参考以下代码的结构与规范，按用户真实需求编写，禁止照抄范例内容：\n" + golden
    }

}
