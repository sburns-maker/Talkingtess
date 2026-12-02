import {test} from "node:test";
import assert from "node:assert/strict";
import {personalProvider} from "./adapter.mjs";
function fake(overrides={}) {
  return {signIn:async()=>({sharing:true}),getSession:async()=>({sharing:true}),listModels:async()=>[{slug:"test"}],streamResponse:async()=>({text:"Hello"}),...overrides};
}
const request={model:"test",messages:[{role:"user",content:"Hi"}]};
test("personal reply",async()=>assert.equal(await personalProvider(fake()).reply(request),"Hello"));
test("commercial mode blocked",async()=>assert.rejects(personalProvider(fake()).reply({...request,mode:"business"}),/personal only/));
test("no consent blocked",async()=>assert.rejects(personalProvider(fake({getSession:async()=>({sharing:false})})).reply(request),/authorize/));
test("limit blocks subsequent calls",async()=>{
 const p=personalProvider(fake({streamResponse:async()=>{throw Object.assign(new Error("limit"),{status:429})}}));
 await assert.rejects(p.reply(request),/limit/);
 await assert.rejects(p.reply(request),/Plan limit/);
});
test("unknown model blocked",async()=>assert.rejects(personalProvider(fake()).reply({...request,model:"unknown"}),/not available/));
