// Local personal-only CLI bridge to the pinned official SIWC SDK.
// Credential contents are never passed via arguments, logged, or returned to UI.
import {spawnSync} from "node:child_process";
import {homedir} from "node:os";
import {join} from "node:path";
import {createChatGPT} from "../private/siwc-devkit/packages/local/dist/index.js";
import {personalProvider} from "./adapter.mjs";
if(process.platform!=="win32") throw Error("Windows protected storage required");
function protect(bytes,encrypt){
 const command="$ErrorActionPreference='Stop'; Add-Type -AssemblyName System.Security; $b=[Convert]::FromBase64String([Console]::In.ReadToEnd()); $s=[System.Security.Cryptography.DataProtectionScope]::CurrentUser; $r=[System.Security.Cryptography.ProtectedData]::"+(encrypt?"Protect":"Unprotect")+"($b,$null,$s); [Console]::Write([Convert]::ToBase64String($r))";
 const r=spawnSync("powershell.exe",["-NoProfile","-NonInteractive","-Command",command],{input:Buffer.from(bytes).toString("base64"),encoding:"utf8",timeout:15000,windowsHide:true});
 if(r.status!==0||!r.stdout.trim())throw Error("Windows credential protection failed");
 return Buffer.from(r.stdout.trim(),"base64");
}
const encryption={id:"tess-windows-dpapi-v1",isAvailable:()=>process.platform==="win32",encrypt:t=>protect(Buffer.from(t,"utf8"),true),decrypt:b=>protect(b,false).toString("utf8")};
const sdk=createChatGPT({appName:"TalkingTess",appId:"talkingtess",redirectPort:0,sendHostId:true,storageDir:join(process.env.LOCALAPPDATA||homedir(),"TalkingTess","chatgpt"),credentialEncryption:encryption,openBrowser:url=>{
 const u=new URL(url);if(u.origin!=="https://auth.openai.com")throw Error("Unexpected authorization origin");
 const r=spawnSync("powershell.exe",["-NoProfile","-NonInteractive","-Command","$u=[Console]::In.ReadToEnd(); Start-Process -FilePath $u"],{input:u.href,encoding:"utf8",timeout:15000,windowsHide:true});
 if(r.status!==0)throw Error("Could not open authorization browser");
}});
const provider=personalProvider(sdk);
let input="";
try{
 for await(const chunk of process.stdin){input+=chunk;if(input.length>200000)throw Error("Request too large");}
 const req=JSON.parse(input);
 let value;
 if(req.op==="status"){const s=await sdk.getSession();value={connected:s.status==="connected",sharing:s.sharing};}
 else if(req.op==="connect")value=await provider.connect();
 else if(req.op==="models")value=await provider.models();
 else if(req.op==="disconnect"){await sdk.disconnect();value={ok:true};}
 else if(req.op==="reply")value={reply:await provider.reply(req)};
 else throw Error("Unknown operation");
 console.log(JSON.stringify({ok:true,value}));
}catch(e){console.log(JSON.stringify({ok:false,code:typeof e?.code==="string"?e.code:"provider_error"}));}
