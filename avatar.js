// Optional local motion clips. They are muted, not generated lip sync.
window.createAvatar = function(portrait, video, label) {
 let clips={},state="idle",last={},generation=0;
 const reduced=matchMedia("(prefers-reduced-motion: reduce)");
 function fallback(){video.pause();video.hidden=true;portrait.hidden=!portrait.getAttribute("src");label.textContent=state+" · portrait preview";}
 function show(next){
  state=next;portrait.dataset.state=next;
  const token=++generation;
  const available=clips[next]||[];
  if(reduced.matches||!available.length){fallback();return}
  const options=available.filter(i=>i!==last[next]);
  const list=options.length?options:available;
  const i=list[Math.floor(Math.random()*list.length)];last[next]=i;
  video.hidden=true;portrait.hidden=!portrait.getAttribute("src");
  video.src="/avatar/"+next+"/"+i;
  video.play().then(()=>{if(token===generation){video.hidden=false;portrait.hidden=true;label.textContent=state+" · motion clip (not live lip sync)";}}).catch(()=>{if(token===generation)fallback()});
 }
 video.addEventListener("ended",()=>show(state));
 video.addEventListener("error",fallback);
 reduced.addEventListener("change",()=>show(state));
 return {setClips(value){clips=value||{};show(state)},show};
};
