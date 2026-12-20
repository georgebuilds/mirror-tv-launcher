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
    val warning: String = danger,
    val focusFill: String = ring,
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
        val banner = if (errorMessage != null) {
            """<div class="banner err" id="rejected" role="alert">${escapeHtml(sanitizeError(errorMessage))}</div>"""
        } else {
            ""
        }
        val body = """<section class="card">
<h2>Enter the code on your TV</h2>
<p class="p">The 8-character code shown on your TV.</p>
<form method="post" action="/unlock" id="unlock">
<input class="code" name="code" type="text" inputmode="text" autocomplete="off" autocapitalize="characters" spellcheck="false" maxlength="12" placeholder="XXXX-XXXX" aria-label="Code on your TV" required autofocus>
<button class="btn wide" type="submit">Open editor</button>
</form>
$banner
<div class="banner err" id="precheck" role="alert" hidden></div>
</section>
<script>
(function(){
var form=document.getElementById('unlock');
var input=form.elements.code;
var note=document.getElementById('precheck');
form.addEventListener('submit',function(e){
if(!/[01IO]/i.test(input.value))return;
e.preventDefault();
var old=document.getElementById('rejected');
if(old)old.hidden=true;
note.textContent="Codes don't use 0, 1, I or O. Check the TV again.";
note.hidden=false;
input.focus();
});
input.addEventListener('input',function(){note.hidden=true;});
})();
</script>"""
        return codePage("Mirror TV · Enter the code", hostLabel, tokens, body)
    }

    fun lockedPage(hostLabel: String, tokens: WebThemeTokens): String = noticePage(
        hostLabel,
        tokens,
        "Session closed",
        "Too many tries. The TV closed this session. On the TV, choose Start new session.",
    )

    fun endedPage(hostLabel: String, tokens: WebThemeTokens): String = noticePage(
        hostLabel,
        tokens,
        "Session ended",
        "This session has ended. On the TV, choose Start new session, then scan the new code.",
    )

    private fun noticePage(hostLabel: String, tokens: WebThemeTokens, heading: String, message: String): String =
        codePage(
            "Mirror TV · $heading",
            hostLabel,
            tokens,
            """<section class="card">
<h2>$heading</h2>
<p class="p">$message</p>
</section>""",
        )

    private fun codePage(title: String, hostLabel: String, tokens: WebThemeTokens, body: String): String =
        """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>$title</title>
<style>${baseCss(tokens)}</style>
</head>
<body>
<main class="wrap">
<header class="head">
<h1>Edit your TV's Home</h1>
<span class="badge">Local network · ${escapeHtml(hostLabel)}</span>
</header>
$body
</main>
</body>
</html>"""

    /**
     * The phone editor with the profile file controls inside it. Without [assets] the page keeps the
     * file controls, open, and says that the editor is missing.
     */
    fun editorPage(
        hostLabel: String,
        token: String,
        formattedCode: String,
        tokens: WebThemeTokens,
        assets: EditorAssets?,
    ): String {
        val safeToken = escapeHtml(token)
        val files = fileControls(escapeHtml(hostLabel), safeToken, escapeHtml(formattedCode), editable = assets != null)
        val header = if (assets == null) {
            """<header class="head"><h1>Your TV's Home</h1></header>
<div class="banner err" role="alert">The editor could not be loaded. You can still use the profile file below.</div>"""
        } else {
            """<header class="head"><h1>Your TV's Home</h1><span class="chip" id="chip"><i></i><span>Connecting</span></span></header>
<noscript><div class="banner">The visual editor needs JavaScript. You can still download the profile file below.</div></noscript>
<div id="editor"></div>"""
        }
        val editorScripts = if (assets == null) {
            ""
        } else {
            """<script>${assets.modelJs}</script>
<script>${assets.sealJs}</script>
<script>${assets.viewJs}</script>
<script>MirrorEditorView.start({root:document.getElementById('editor'),chip:document.getElementById('chip'),base:'/t/$safeToken/',env:window.mirrorEditorEnv});</script>
"""
        }
        return """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Mirror TV · Your TV's Home</title>
<style>${baseCss(tokens)}${assets?.css.orEmpty()}</style>
</head>
<body>
<main class="wrap">
$header
$files
</main>
${editorScripts}<script>
(function(){
var url='/t/$safeToken/profile.json';
var box=document.getElementById('json');
var file=document.getElementById('file');
var drop=document.getElementById('drop');
var send=document.getElementById('send');
var edit=document.getElementById('open-copy');
var status=document.getElementById('status');
function show(ok,msg){status.className='banner '+(ok?'ok':'err');status.textContent=msg;}
function loadFile(f){
if(!f)return;
if(f.size>524288){show(false,'File exceeds 512 KiB.');return;}
var r=new FileReader();
r.onload=function(){box.value=r.result;show(true,'Loaded '+f.name+(edit?'. Open it in the editor, or send it to the TV.':'. Press Send to TV for review.'));};
r.readAsText(f,'utf-8');
}
file.addEventListener('change',function(){loadFile(file.files[0]);});
drop.addEventListener('dragover',function(e){e.preventDefault();});
drop.addEventListener('drop',function(e){e.preventDefault();if(e.dataTransfer&&e.dataTransfer.files)loadFile(e.dataTransfer.files[0]);});
function chosen(){
if(box.value.trim())return box.value;
show(false,'Choose a JSON file or paste profile JSON first.');
return null;
}
if(edit)edit.addEventListener('click',function(){
var body=chosen();
if(body===null)return;
var detail={text:body,ok:false,message:''};
document.dispatchEvent(new CustomEvent('mirror:open-copy',{detail:detail}));
if(detail.message)show(detail.ok,detail.message);
else{status.className='';status.textContent='';}
});
send.addEventListener('click',function(){
var body=chosen();
if(body===null)return;
send.disabled=true;
fetch(url,{method:'POST',headers:{'Content-Type':'application/json'},body:body})
.then(function(res){return res.json().catch(function(){return {};}).then(function(d){return {ok:res.ok,status:res.status,data:d};});})
.then(function(r){
if(r.ok){show(true,'Profile received on the TV. Use your TV remote to inspect Preview layout and press Apply or Cancel. This local session is now closed.');document.dispatchEvent(new CustomEvent('mirror:file-sent'));}
else if(r.status===409){show(false,'Another phone sent just before you. This file was not sent.');document.dispatchEvent(new CustomEvent('mirror:send-conflict'));}
else{send.disabled=false;show(false,'TV rejected profile (HTTP '+r.status+'): '+(r.data.error||'Invalid layout profile.')+' Fix the JSON and try again.');}
})
.catch(function(){send.disabled=false;show(false,'Could not reach the TV. Check if the session is still open.');});
});
})();
</script>
</body>
</html>"""
    }

    /** The profile file controls. They are open, and cannot open a copy, when there is no editor. */
    private fun fileControls(safeHost: String, safeToken: String, safeCode: String, editable: Boolean): String {
        val openCopy = if (editable) {
            """<button class="btn quiet" id="open-copy" data-focus="open-copy" type="button">Open in editor</button>
"""
        } else {
            ""
        }
        val curlPull = "curl -fsS -H 'X-Mirror-Code: $safeCode' http://$safeHost/profile.json -o mirror-layout.json"
        val curlPush = "curl -fsS -X POST -H 'X-Mirror-Code: $safeCode' -H 'Content-Type: application/json' --data-binary @mirror-layout.json http://$safeHost/profile.json"
        return """<details class="card" id="files"${if (editable) "" else " open"}>
<summary>Work with the file</summary>
<h2>Download current profile</h2>
<p class="p">Download the TV's active layout profile JSON to edit on this device or pass to a local assistant.</p>
<a class="btn" href="/t/$safeToken/profile.json" download="mirror-layout.json">Download mirror-layout.json</a>
<h2>Send a profile file</h2>
<label class="drop" id="drop" for="file">
<strong>Choose a JSON file or drop it here</strong>
Up to 512 KiB · UTF-8 JSON (v1)
<input id="file" type="file" accept=".json,application/json">
</label>
<textarea id="json" rows="7" spellcheck="false" aria-label="Layout JSON" placeholder="Or paste layout JSON here..."></textarea>
<div class="actions">
$openCopy<button class="btn" id="send" type="button">Send to TV for review</button>
</div>
<div id="status" role="status" aria-live="polite"></div>
<details>
<summary>Command line (curl)</summary>
<pre class="curl">$curlPull
$curlPush</pre>
</details>
</details>"""
    }

    private fun baseCss(tokens: WebThemeTokens): String {
        val btnBg = if (tokens.isDark) escapeHtml(tokens.ring) else escapeHtml(tokens.accentDeep)
        return """*{box-sizing:border-box}
:root{--bg:${escapeHtml(tokens.bg)};--surface:${escapeHtml(tokens.surface)};--art:${escapeHtml(tokens.art)};--border:${escapeHtml(tokens.border)};--text:${escapeHtml(tokens.text)};--secondary:${escapeHtml(tokens.secondary)};--ring:${escapeHtml(tokens.ring)};--btn:$btnBg;--accent-text:${escapeHtml(tokens.accentText)};--success:${escapeHtml(tokens.success)};--warning:${escapeHtml(tokens.warning)};--danger:${escapeHtml(tokens.danger)}}
[hidden]{display:none!important}
body{margin:0;background:var(--bg);color:var(--text);font:15px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:20px 16px}
.wrap{max-width:680px;margin:0 auto}
.head{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-bottom:14px}
h1{font-size:18px;font-weight:700;margin:0}
h2{font-size:13px;font-weight:700;letter-spacing:.04em;text-transform:uppercase;color:var(--secondary);margin:14px 0 8px}
.card>h2:first-child{margin-top:0}
.badge{font-size:12px;font-weight:600;color:var(--secondary);background:var(--surface);border:1px solid var(--border);border-radius:999px;padding:2px 10px}
.card{background:var(--surface);border:1px solid var(--border);border-radius:10px;padding:16px;margin-bottom:12px}
.p{margin:0 0 12px;font-size:14px;color:var(--secondary)}
.btn{display:inline-flex;align-items:center;justify-content:center;min-height:48px;cursor:pointer;font-family:inherit;font-size:15px;font-weight:700;line-height:1.2;padding:10px 16px;border-radius:8px;border:1px solid var(--btn);background:var(--btn);color:var(--accent-text);text-decoration:none}
.btn.wide{display:flex;width:100%}
.btn:disabled{opacity:.55;cursor:default}
.actions{display:flex;flex-wrap:wrap;gap:8px}
.actions .btn{flex:1 1 200px}
:focus-visible{outline:3px solid var(--ring);outline-offset:2px}
.drop{display:block;border:1.5px dashed var(--border);background:var(--art);border-radius:8px;padding:14px;text-align:center;margin-bottom:10px;font-size:13.5px;color:var(--secondary);cursor:pointer}
.drop strong{color:var(--text);display:block;margin-bottom:2px}
.drop input{display:none}
textarea{width:100%;border:1px solid var(--border);border-radius:8px;background:var(--art);color:var(--text);font:16px/1.45 ui-monospace,Menlo,monospace;padding:9px 10px;margin-bottom:10px;resize:vertical}
.code{width:100%;border:1px solid var(--border);border-radius:8px;background:var(--art);color:var(--text);font:700 20px/1.3 ui-monospace,Menlo,monospace;letter-spacing:.12em;padding:12px;margin-bottom:12px;text-align:center}
.banner{border-radius:8px;padding:10px 12px;font-size:13.5px;font-weight:600;margin-top:10px;margin-bottom:10px;border:1px solid var(--border);background:var(--art);color:var(--text)}
.banner.ok{border-left:4px solid var(--success)}
.banner.err{border-left:4px solid var(--danger)}
summary{cursor:pointer;min-height:48px;line-height:20px;padding:14px 0;font-size:13px;font-weight:700;letter-spacing:.04em;text-transform:uppercase;color:var(--secondary)}
.curl{font:11.5px/1.45 ui-monospace,Menlo,monospace;background:var(--art);border:1px solid var(--border);border-radius:8px;padding:10px;overflow-x:auto;color:var(--text);margin:0;white-space:pre-wrap;word-break:break-all}"""
    }
}
