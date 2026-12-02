// Stop discards late results; it does not claim to terminate server inference.
(function(root){
 function createPlaybackGate(){
  let generation=0;
  return {begin(){return ++generation},cancel(){generation++},current(token){return token===generation}};
 }
 if(typeof module!=="undefined"&&module.exports)module.exports={createPlaybackGate};
 else root.createPlaybackGate=createPlaybackGate;
})(typeof window!=="undefined"?window:globalThis);
