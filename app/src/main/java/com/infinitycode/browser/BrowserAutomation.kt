package com.infinitycode.browser

import org.json.JSONArray
import org.json.JSONObject

/** One interactive element from a page snapshot, addressed by its stable [ref] within the page. */
data class BrowserSnapshotItem(
    val ref: String,
    val tag: String,
    val type: String = "",
    val text: String = "",
    val href: String = "",
    val name: String = "",
    val placeholder: String = "",
)

/**
 * JavaScript snippets for agent-driving the in-app WebView (the evaluateJavascript
 * equivalent of AntiGem's browser automation): snapshot interactive elements with
 * stable refs, then click/fill/scroll them by ref or visible text.
 */
object BrowserAutomationScripts {

    fun snapshotScript(): String = """
        (function () {
          var els = Array.prototype.slice.call(
            document.querySelectorAll('a,button,input,select,textarea,[role="button"]')
          ).filter(function (el) {
            var r = el.getClientRects();
            return r.length > 0 && el.offsetParent !== null;
          });
          els.forEach(function (el, i) { el.setAttribute('data-inf-ref', 'e' + i); });
          return JSON.stringify(els.slice(0, 200).map(function (el, i) {
            return {
              ref: 'e' + i,
              tag: el.tagName.toLowerCase(),
              type: el.getAttribute('type') || '',
              text: ((el.innerText || el.value || el.getAttribute('aria-label') || el.placeholder || '').trim().slice(0, 120)),
              href: el.href || '',
              name: el.getAttribute('name') || '',
              placeholder: el.getAttribute('placeholder') || ''
            };
          }));
        })();
    """.trimIndent()

    fun clickByRefScript(ref: String): String {
        val quoted = JSONObject.quote(ref)
        return """
        (function () {
          var el = document.querySelector('[data-inf-ref=' + $quoted + ']');
          if (!el) return 'not_found';
          el.scrollIntoView({block: 'center'});
          el.focus();
          el.click();
          return 'ok';
        })();
        """.trimIndent()
    }

    fun clickByTextScript(text: String): String {
        val quoted = JSONObject.quote(text)
        return """
        (function () {
          var needle = $quoted.toLowerCase();
          var els = document.querySelectorAll('a,button,input,select,textarea,[role="button"]');
          for (var i = 0; i < els.length; i++) {
            var el = els[i];
            var label = ((el.innerText || el.value || el.getAttribute('aria-label') || el.placeholder || '')).trim().toLowerCase();
            if (label && label.indexOf(needle) !== -1) {
              el.scrollIntoView({block: 'center'});
              el.focus();
              el.click();
              return 'ok';
            }
          }
          return 'not_found';
        })();
        """.trimIndent()
    }

    fun fillByRefScript(ref: String, value: String): String {
        val quotedRef = JSONObject.quote(ref)
        val quotedValue = JSONObject.quote(value)
        return """
        (function () {
          var el = document.querySelector('[data-inf-ref=' + $quotedRef + ']');
          if (!el) return 'not_found';
          el.focus();
          var v = $quotedValue;
          if (el.isContentEditable) {
            document.execCommand('selectAll', false, null);
            document.execCommand('insertText', false, v);
          } else {
            var setter = Object.getOwnPropertyDescriptor(
              Object.getPrototypeOf(el), 'value'
            );
            if (setter && setter.set) { setter.set.call(el, v); }
            else { el.value = v; }
          }
          el.dispatchEvent(new Event('input', {bubbles: true}));
          el.dispatchEvent(new Event('change', {bubbles: true}));
          return 'ok';
        })();
        """.trimIndent()
    }

    fun scrollScript(dy: Int): String = "window.scrollBy(0, $dy); 'ok'"

    fun clickFirstFileInputScript(): String =
        "(function () { var el = document.querySelector('input[type=\"file\"]'); if (!el) return 'not_found'; el.click(); return 'ok'; })()"
}

/** Parses the JSON string returned by [BrowserAutomationScripts.snapshotScript]. */
fun parseBrowserSnapshotJson(raw: String): List<BrowserSnapshotItem> {
    if (raw.isBlank() || raw == "null") return emptyList()
    return try {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val ref = o.optString("ref", "")
            if (ref.isBlank()) {
                null
            } else {
                BrowserSnapshotItem(
                    ref = ref,
                    tag = o.optString("tag", ""),
                    type = o.optString("type", ""),
                    text = o.optString("text", ""),
                    href = o.optString("href", ""),
                    name = o.optString("name", ""),
                    placeholder = o.optString("placeholder", ""),
                )
            }
        }
    } catch (_: Throwable) {
        emptyList()
    }
}
