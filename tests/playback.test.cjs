const {test}=require("node:test");
const assert=require("node:assert/strict");
const {createPlaybackGate}=require("../playback.js");
test("stop rejects stale audio or video",()=>{const g=createPlaybackGate();const token=g.begin();assert.equal(g.current(token),true);g.cancel();assert.equal(g.current(token),false);assert.equal(g.current(g.begin()),true)});
test("a new turn invalidates previous audio",()=>{const g=createPlaybackGate();const a=g.begin();const b=g.begin();assert.equal(g.current(a),false);assert.equal(g.current(b),true)});
