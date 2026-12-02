// Camera preview and explicit one-frame local analysis; no background capture.
window.setupCamera=function({preview,toggle,ask,question,result,post}){
 let stream=null,pending=false,epoch=0;
 function stop(){epoch++;if(stream)stream.getTracks().forEach(t=>t.stop());stream=null;preview.srcObject=null;preview.hidden=true;toggle.textContent="Enable camera";ask.disabled=true;}
 toggle.onclick=async()=>{
  if(stream||pending){stop();return}
  const id=++epoch;pending=true;toggle.textContent="Cancel camera request";
  try{
   const s=await navigator.mediaDevices.getUserMedia({video:{width:{ideal:640},height:{ideal:480}},audio:false});
   if(id!==epoch){s.getTracks().forEach(t=>t.stop());return}
   stream=s;preview.srcObject=s;preview.hidden=false;await preview.play();
   if(id!==epoch)return;
   toggle.textContent="Disable camera";ask.disabled=false;
  }catch(e){stop();result.textContent="Camera unavailable: "+e.message}finally{pending=false}
 };
 ask.onclick=async()=>{
  if(!stream||!preview.videoWidth)return;
  ask.disabled=true;const id=epoch;
  try{
   const c=document.createElement("canvas");const scale=Math.min(1,640/Math.max(preview.videoWidth,preview.videoHeight));c.width=Math.max(1,Math.round(preview.videoWidth*scale));c.height=Math.max(1,Math.round(preview.videoHeight*scale));c.getContext("2d").drawImage(preview,0,0,c.width,c.height);
   const image=c.toDataURL("image/jpeg",.8).split(",")[1];
   result.textContent="Analyzing one frame locally…";
   const r=await post("/vision",{image,text:question.value.trim()||"What can you see?"});
   const j=await r.json();if(id===epoch)result.textContent=j.reply;
  }catch(e){if(id===epoch)result.textContent=e.message}finally{if(id===epoch&&stream)ask.disabled=false}
 };
 window.addEventListener("pagehide",stop);
 if(!navigator.mediaDevices||!navigator.mediaDevices.getUserMedia)toggle.disabled=true;
 return {stop};
};
