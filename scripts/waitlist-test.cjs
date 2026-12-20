const net=require("net"),fs=require("fs"),assert=require("assert/strict"),crypto=require("crypto");
const messages=[];
const smtp=net.createServer(s=>{
 s.setEncoding("utf8");s.write("220 localhost SMTP\r\n");
 let buffer="",msg=null;
 s.on("data",chunk=>{
 buffer+=chunk;
 while(buffer.includes("\r\n")){
 const i=buffer.indexOf("\r\n"),line=buffer.slice(0,i);buffer=buffer.slice(i+2);
 if(msg!==null){if(line!=="."){msg+=line+"\n";continue}messages.push(msg);msg=null;}
 else if(line==="DATA"){s.write("354 send\r\n");msg="";continue}
 else if(line==="QUIT"){s.end("221 done\r\n");continue}
 s.write("250 OK\r\n")
 }
 })
});
const url="http://127.0.0.1:18765",secret=()=>crypto.randomBytes(24).toString("hex"),pass=secret(),email="admin@hospital.demo";
const env={PATH:process.env.PATH,SystemRoot:process.env.SystemRoot,SPRING_PROFILES_ACTIVE:"demo",APP_DOCTOR_SMTP:"true",BIND_ADDRESS:"127.0.0.1",SPRING_MAIL_TEST_CONNECTION:"true",APP_SEED_DEMO:"true",APP_JWT_SECRET:secret(),APP_BOOTSTRAP_EMAIL:email,APP_BOOTSTRAP_PASSWORD:pass,APP_MAIL_MODE:"demo",SMTP_HOST:"127.0.0.1",SMTP_PORT:"18766",APP_BASE_URL:url,APP_ACCOUNT_SETUP_DELIVERY:"staff-link",APP_JOBS_ROLLING:"true",APP_JOBS_REMINDER_CRON:"*/5 * * * * *",PORT:"18765",HOSPITAL_DATA_PATH:"./test-"+secret()};
async function api(path,body,token,method=body?"POST":"GET"){
 const r=await fetch(url+"/api/"+path,{method,headers:{"Content-Type":"application/json",...(token?{Authorization:"Bearer "+token}:{})},body:body?JSON.stringify(body):undefined});
 if(!r.ok)throw Error(path+" "+r.status+" "+(await r.text()).slice(0,150));
 return r.status===204?null:r.json()
}
const delay=ms=>new Promise(r=>setTimeout(r,ms));
smtp.listen(18766,"127.0.0.1",async()=>{
const fd=fs.openSync("waitlist-test.log","w");
const app=require("child_process").spawn("java",["-jar",process.argv[2] || "target/hospital-appointment-system-1.0.0.jar"],{env,stdio:["ignore",fd,fd],windowsHide:true});
try{
for(let i=0;i<120 && app.exitCode===null;i++){
 await delay(1000);
 if(fs.readFileSync("waitlist-test.log","utf8").includes("No-show model trained on startup")){await delay(4000);break}
}
assert.equal((await api("auth/options")).demo,true);
const {token}=await api("auth/login",{email,password:"DemoPass123!"});
const add=(path,obj)=>api(path,obj,token);
const user=await api("auth/login",{email:"patient1@example.test",password:"DemoPass123!"});const dep=await add("departments",{name:"Testing"});
const doc=await add("doctors",{name:"Example Doctor",email:"doctor@example.org",specialty:"General",departmentId:dep.id,obstetric:false});
const t=m=>new Date(Date.now()+(330+120+m)*60000).toISOString().slice(0,16);
const slot=async m=>add("slots",{doctorId:doc.id,startsAt:t(m),endsAt:t(m+20)});

const p=await add("patients",{name:"Example Patient",email:"patient@example.org",phone:"1234567890",birthDate:"2001-01-01"});
const password="Temp!9"+secret();
await add("patients/"+p.id+"/account",{password});
await add("doctors/"+doc.id+"/account",{password});
const login=async(email,password)=> (await api("auth/login",{email,password})).token;
const pt=await login("patient@example.org",password), dr=await login("doctor@example.org",password),other=await login("doctor@hospital.demo","DemoPass123!");
const care="profile/care/",queue=care+"doctor-queue",join=care+"queue/"+doc.id+"/join";
await api(join,{},pt);
await assert.rejects(api(join,{},pt),/409/);
await assert.rejects(api(queue,null,pt),/403/);
const [w]=await api(queue,null,dr);
assert.equal(w.patient,"Example Patient");
assert(!(await api(queue,null,other)).some(r=>r.id===w.id));
const approve=queue+"/"+w.id+"/confirm",time={start:t(0),end:t(20)};
await assert.rejects(api(approve,time,other),/404/);
const a=await api(approve,time,dr);
await assert.rejects(api(approve,time,dr),/409/);
assert.equal((await api(queue,null,dr)).length,0);
assert.equal((await api(care+"queue",null,pt)).length,0);
assert((await api("profile",null,pt)).appointments.some(v=>v.id===a.id&&v.confirmed&&v.status==="BOOKED"));
for(let i=0;i<15&&messages.length<2;i++)await delay(1000);
assert.equal(messages.length,2);
assert(messages[0].includes("To: doctor@example.org")&&messages[0].includes("New waitlist request"));
assert(messages[1].includes("To: patient@example.org")&&messages[1].includes("Appointment confirmed")&&messages[1].includes("Example Doctor"));
const free=await slot(40);
await api(join,{},pt);
const [next]=await api(queue,null,dr);
assert((await api(care+"doctor-openings?date="+t(40).slice(0,10),null,dr)).some(s=>s.id===free.id));
await api(queue+"/"+next.id+"/confirm",{slotId:free.id},dr);
const day=t(3*1440).slice(0,10);
const second=await add("doctors",{name:"Another Doctor",email:"second@example.test",specialty:"General",departmentId:dep.id,obstetric:false});
const occupied=await add("slots",{doctorId:second.id,startsAt:day+"T09:00",endsAt:day+"T09:30"});
await api(care+"book",{slotId:occupied.id},pt);
await api(join,{},pt);
const [pending]=await api(queue,null,dr);
const target=queue+"/"+pending.id;
const choices=target+"/choices?date="+day;
await assert.rejects(api(choices,null,other),/404/);
await assert.rejects(api(target+"/confirm",{start:day+"T09:00",end:day+"T09:30"},dr),/409/);
const suggestion=await api(choices,null,dr);
assert.equal(suggestion.start.slice(0,16),day+"T09:30");
assert.equal(suggestion.end.slice(0,16),day+"T10:00");
await add("slots",{doctorId:doc.id,startsAt:day+"T09:00",endsAt:day+"T09:30"});
assert.equal((await api(choices,null,dr)).openings.length,0);
const visit=await api(target+"/confirm",{start:suggestion.start,end:suggestion.end},dr);
assert((await api("profile",null,pt)).appointments.some(v=>v.id===visit.id&&v.confirmed));
console.log("PASS 9 AM conflict, mutual availability, private suggestions and 9:30 confirmation");
console.log("PASS doctor isolation, duplicate prevention, custom and existing times, confirmed patient dashboard, both emails");
}finally{app.kill();smtp.close()}
});
