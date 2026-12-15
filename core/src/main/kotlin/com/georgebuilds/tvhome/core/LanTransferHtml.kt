package com.georgebuilds.tvhome.core

data class WebThemeTokens(
    val isDark: Boolean,
    val bg: String,
    val surface: String,
    val art: String,
    val border: String,
    val text: String,
    val secondary: String,
    val ring: String,
    val accentDeep: String,
    val accentText: String,
    val success: String,
    val danger: String,
)

object LanTransferHtml {
    private const val MAX_ERROR_LENGTH = 160

    fun escapeHtml(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&#39;")
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    fun sanitizeError(raw: String?): String {
        if (raw == null) return "Invalid layout profile."
        val out = StringBuilder(minOf(raw.length, MAX_ERROR_LENGTH))
        var pendingSpace = false
        for (ch in raw) {
            if (Character.isISOControl(ch) || ch.isWhitespace()) {
                if (out.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace && out.length < MAX_ERROR_LENGTH) {
                    out.append(' ')
                    pendingSpace = false
                }
                if (out.length < MAX_ERROR_LENGTH) {
                    out.append(ch)
                }
            }
        }
        val cleaned = out.toString()
        return cleaned.ifEmpty { "Invalid layout profile." }
    }

    fun unlockPage(
        hostLabel: String,
        tokens: WebThemeTokens,
        errorMessage: String? = null,
    ): String {
        val safeHost = escapeHtml(hostLabel)
        val banner = if (errorMessage != null) {
            """<div class="banner err" role="alert">${escapeHtml(sanitizeError(errorMessage))}</div>"""
        } else {
            ""
        }
        return """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Mirror TV · Enter session code</title>
<style>${baseCss(tokens)}</style>
</head>
<body>
<main class="wrap">
<header class="head">
<h1>Mirror TV · Enter session code</h1>
<span class="badge">$safeHost</span>
</header>
<section class="card">
<h2>Session code shown on TV</h2>
<p class="p">Type the 8-character code displayed on your TV screen (hyphen optional, not case-sensitive).</p>
<form method="post" action="/unlock">
<input class="code" name="code" type="text" inputmode="text" autocomplete="off" autocapitalize="characters" spellcheck="false" maxlength="12" placeholder="XXXX-XXXX" required autofocus>
<button class="btn" type="submit">Continue</button>
</form>
$banner
</section>
</main>
</body>
</html>"""
    }

    fun transferPage(
        hostLabel: String,
        token: String,
        formattedCode: String,
        tokens: WebThemeTokens,
    ): String {
        val safeHost = escapeHtml(hostLabel)
        val safeToken = escapeHtml(token)
        val safeCode = escapeHtml(formattedCode)
        val curlPull = "curl -fsS -H 'X-Mirror-Code: $safeCode' http://$safeHost/profile.json -o mirror-layout.json"
        val curlPush = "curl -fsS -X POST -H 'X-Mirror-Code: $safeCode' -H 'Content-Type: application/json' --data-binary @mirror-layout.json http://$safeHost/profile.json"
        return """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Mirror TV · Layout profile</title>
<style>${baseCss(tokens)}</style>
</head>
<body>
<main class="wrap">
<header class="head">
<h1>Mirror TV · Layout profile</h1>
<span class="badge">Local network · $safeHost</span>
</header>
<section class="card">
<h2>1. Export current profile</h2>
<p class="p">Download the TV's active layout profile JSON to edit on this device or pass to a local assistant.</p>
<a class="btn" href="/t/$safeToken/profile.json" download="mirror-layout.json">Download mirror-layout.json</a>
</section>
<section class="card">
<h2>2. Send edited profile to TV</h2>
<label class="drop" id="drop" for="file">
<strong>Choose a JSON file or drop it here</strong>
Up to 512 KiB · UTF-8 JSON (v1, v2, or v3)
<input id="file" type="file" accept=".json,application/json">
</label>
<textarea id="json" rows="7" spellcheck="false" placeholder="Or paste layout JSON here..."></textarea>
<button class="btn" id="send" type="button">Send to TV for review</button>
<div id="status" role="status" aria-live="polite"></div>
</section>
<details class="card">
<summary>Command line (curl)</summary>
<pre class="curl">$curlPull
$curlPush</pre>
</details>
</main>
<script>
(function(){
var url='/t/$safeToken/profile.json';
var box=document.getElementById('json');
var file=document.getElementById('file');
var drop=document.getElementById('drop');
var send=document.getElementById('send');
var status=document.getElementById('status');
function show(ok,msg){status.className='banner '+(ok?'ok':'err');status.textContent=msg;}
function loadFile(f){
if(!f)return;
if(f.size>524288){show(false,'File exceeds 512 KiB.');return;}
var r=new FileReader();
r.onload=function(){box.value=r.result;show(true,'Loaded '+f.name+'. Press Send to TV for review.');};
r.readAsText(f,'utf-8');
}
file.addEventListener('change',function(){loadFile(file.files[0]);});
drop.addEventListener('dragover',function(e){e.preventDefault();});
drop.addEventListener('drop',function(e){e.preventDefault();if(e.dataTransfer&&e.dataTransfer.files)loadFile(e.dataTransfer.files[0]);});
send.addEventListener('click',function(){
var body=box.value;
if(!body.trim()){show(false,'Choose a JSON file or paste profile JSON first.');return;}
send.disabled=true;
fetch(url,{method:'POST',headers:{'Content-Type':'application/json'},body:body})
.then(function(res){return res.json().catch(function(){return {};}).then(function(d){return {ok:res.ok,status:res.status,data:d};});})
.then(function(r){
if(r.ok){show(true,'Profile received on the TV. Use your TV remote to inspect Preview layout and press Apply or Cancel. This local session is now closed.');}
else{send.disabled=false;show(false,'TV rejected profile (HTTP '+r.status+'): '+(r.data.error||'Invalid layout profile.')+' Fix the JSON and try again.');}
})
.catch(function(){send.disabled=false;show(false,'Could not reach the TV. Check if the session is still open.');});
});
})();
</script>
</body>
</html>"""
    }

    private fun baseCss(tokens: WebThemeTokens): String {
        val btnBg = if (tokens.isDark) escapeHtml(tokens.ring) else escapeHtml(tokens.accentDeep)
        return """*{box-sizing:border-box}
:root{--bg:${escapeHtml(tokens.bg)};--surface:${escapeHtml(tokens.surface)};--art:${escapeHtml(tokens.art)};--border:${escapeHtml(tokens.border)};--text:${escapeHtml(tokens.text)};--secondary:${escapeHtml(tokens.secondary)};--btn:$btnBg;--accent-text:${escapeHtml(tokens.accentText)};--success:${escapeHtml(tokens.success)};--danger:${escapeHtml(tokens.danger)}}
body{margin:0;background:var(--bg);color:var(--text);font:15px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:20px}
.wrap{max-width:680px;margin:0 auto}
.head{display:flex;align-items:baseline;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-bottom:14px}
h1{font-size:18px;font-weight:700;margin:0}
h2{font-size:13px;font-weight:700;letter-spacing:.04em;text-transform:uppercase;color:var(--secondary);margin:0 0 8px}
.badge{font-size:12px;font-weight:600;color:var(--secondary);background:var(--surface);border:1px solid var(--border);border-radius:999px;padding:2px 10px}
.card{background:var(--surface);border:1px solid var(--border);border-radius:10px;padding:16px;margin-bottom:12px}
.p{margin:0 0 12px;font-size:14px;color:var(--secondary)}
.btn{display:inline-block;cursor:pointer;font:700 14px/1.2 inherit;padding:10px 16px;border-radius:8px;border:1px solid var(--btn);background:var(--btn);color:var(--accent-text);text-decoration:none}
.btn:disabled{opacity:.55;cursor:default}
.drop{display:block;border:1.5px dashed var(--border);background:var(--art);border-radius:8px;padding:14px;text-align:center;margin-bottom:10px;font-size:13.5px;color:var(--secondary);cursor:pointer}
.drop strong{color:var(--text);display:block;margin-bottom:2px}
.drop input{display:none}
textarea{width:100%;border:1px solid var(--border);border-radius:8px;background:var(--art);color:var(--text);font:12.5px/1.45 ui-monospace,Menlo,monospace;padding:9px 10px;margin-bottom:10px;resize:vertical}
.code{width:100%;border:1px solid var(--border);border-radius:8px;background:var(--art);color:var(--text);font:700 20px/1.3 ui-monospace,Menlo,monospace;letter-spacing:.12em;padding:10px 12px;margin-bottom:12px;text-align:center}
.banner{border-radius:8px;padding:10px 12px;font-size:13.5px;font-weight:600;margin-top:10px;border:1px solid var(--border);background:var(--art);color:var(--text)}
.banner.ok{border-left:4px solid var(--success)}
.banner.err{border-left:4px solid var(--danger)}
summary{cursor:pointer;font-size:13px;font-weight:700;letter-spacing:.04em;text-transform:uppercase;color:var(--secondary)}
.curl{font:11.5px/1.45 ui-monospace,Menlo,monospace;background:var(--art);border:1px solid var(--border);border-radius:8px;padding:10px;overflow-x:auto;color:var(--text);margin:10px 0 0;white-space:pre-wrap;word-break:break-all}"""
    }
}
