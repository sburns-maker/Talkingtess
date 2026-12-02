"use strict";
const $=id=>document.getElementById(id);
let busy=false,rec=null,stream=null,timer=null,token=0,audioUrl=null,videoUrl=null,ready=false;
const avatar=window.createAvatar($("portrait"),$("motion"),$("state"));
function state(s){avatar.show(s)}
function status(s){$("status").textContent=s}
function setBusy(b){busy=b;$("send").disabled=b;$("clear").disabled=b;$("mic").disabled=!ready||(b&&!rec)}
function stop(){token++;$("audio").pause();$("videoReply").pause();$("videoReply").hidden=true;state("idle")}
function add(role,text){const p=document.createElement("p");p.className=role;p.textContent=(role==="user"?"You: ":"Tess: ")+text;$("log").append(p);$("log").scrollTop=$("log").scrollHeight}
async function request(path,data){const r=await fetch(path,data===undefined?{cache:"no-store"}:{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(data),cache:"no-store"});if(!r.ok){let msg="Request failed ("+r.status+")";try{msg=(await r.json()).error||msg}catch{}throw Error(msg)}return r}
async function send(){if(busy)return;const text=$("text").value.trim();if(!text)return;stop();const current=++token;setBusy(true);state("thinking");status("Thinking…");try{
 const result=await (await request("/chat",{text})).json();add("user",text);add("assistant",result.reply);$("text").value="";
 if(current===token&&$("voice").checked){
  const video=$("render").checked;status(video?"Rendering offline video (slow)…":"Generating Tess’s voice…");
  const blob=await (await request(video?"/render":"/speak",{text:result.reply.slice(0,video?500:1000)})).blob();
  if(current===token){const player=$(video?"videoReply":"audio");if(video){if(videoUrl)URL.revokeObjectURL(videoUrl);videoUrl=URL.createObjectURL(blob);player.src=videoUrl;player.hidden=false}else{if(audioUrl)URL.revokeObjectURL(audioUrl);audioUrl=URL.createObjectURL(blob);player.src=audioUrl}
   try{await player.play();status("Speaking")}catch{status("Tap play to hear Tess")}
  }
 }else if(current===token)status("Ready");
 }catch(e){status(e.message)}finally{setBusy(false);if($("audio").paused&&$("videoReply").paused)state("idle")}
}
$("form").onsubmit=e=>{e.preventDefault();send()};
for(const id of ["audio","videoReply"]){$(id).addEventListener("play",()=>state("speaking"));$(id).addEventListener("ended",()=>{state("idle");status("Ready")});$(id).addEventListener("pause",()=>{if($("audio").paused&&$("videoReply").paused&&!busy)state("idle")})}
$("stop").onclick=()=>{stop();status(busy?"Playback stopped; processing may finish.":"Stopped")};
$("ref").onclick=()=>{if(busy)return;stop();$("audio").src="/reference";$("audio").play().catch(()=>status("Tap play"))};
$("clear").onclick=async()=>{if(busy||!confirm("Delete Tess’s saved phone conversations?"))return;setBusy(true);try{await request("/clear",{});$("log").replaceChildren();status("History cleared")}catch(e){status(e.message)}finally{setBusy(false)}};
$("mic").onclick=async()=>{
 if(rec){if(rec.state==="recording")rec.stop();return}
 if(busy||!ready)return;
 stop();setBusy(true);
 try{
  stream=await navigator.mediaDevices.getUserMedia({audio:{echoCancellation:true,noiseSuppression:true}});
  const chunks=[];const recorder=new MediaRecorder(stream);rec=recorder;
  recorder.ondataavailable=e=>{if(e.data.size)chunks.push(e.data)};
  recorder.onstop=async()=>{
   clearTimeout(timer);stream?.getTracks().forEach(t=>t.stop());stream=null;rec=null;$("mic").textContent="Talk";setBusy(true);let auto=false;
   try{
    const blob=new Blob(chunks,{type:recorder.mimeType});if(!blob.size||blob.size>8*1024*1024)throw Error("Invalid recording");
    const bytes=new Uint8Array(await blob.arrayBuffer());let binary="";for(let i=0;i<bytes.length;i+=8192)binary+=String.fromCharCode(...bytes.subarray(i,i+8192));
    status("Transcribing locally…");state("thinking");
    const r=await (await request("/transcribe",{audio:btoa(binary)})).json();$("text").value=r.text;auto=$("auto").checked&&!!r.text.trim();status("Review your message or send");
   }catch(e){status(e.message)}finally{setBusy(false);state("idle");if(auto)send()}
  };
  recorder.start();$("mic").textContent="Finish talking";setBusy(true);state("listening");status("Listening…");timer=setTimeout(()=>{if(recorder.state==="recording")recorder.stop()},30000);
 }catch(e){stream?.getTracks().forEach(t=>t.stop());stream=null;rec=null;setBusy(false);state("idle");status("Microphone unavailable: "+e.message)}
};
window.addEventListener("pagehide",()=>{clearTimeout(timer);if(rec){rec.onstop=null;try{rec.stop()}catch{}}stream?.getTracks().forEach(t=>t.stop());stop()});
(async()=>{try{
 const s=await (await request("/status")).json();if(s.portrait){$("portrait").src="/portrait";$("portrait").hidden=false}avatar.setClips(s.clips);
 ready=!!s.microphone&&!!navigator.mediaDevices&&!!window.MediaRecorder;$("voice").disabled=!s.voice;$("voice").checked=!!s.voice;$("render").disabled=!s.render||!s.voice;$("ref").disabled=!s.reference;
 for(const m of await (await request("/history")).json())add(m.role,m.content);setBusy(false);status(s.voice?"Ready":"Text ready; voice setup not complete");
 }catch(e){status(e.message);setBusy(true)}})();
