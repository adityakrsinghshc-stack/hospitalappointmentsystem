const assert = require("node:assert/strict");
const vm = require("node:vm");
const src = require("node:fs").readFileSync("src/main/resources/static/app.js","utf8");
const context = vm.createContext({document:{getElementById:()=>({})}});
vm.runInContext(src.slice(0,src.indexOf("async function exportReport")) +
  "\n" + src.slice(src.indexOf("function detailPairs"),src.indexOf("\n}",src.indexOf("function detailPairs"))+2), context);
async function check() {
  vm.runInContext('session={role:"ADMIN"}',context);
  const shift = {doctorName:"Dr. <Test>", startsAt:"2026-12-18T00:00:00",endsAt:"2026-12-19T00:00:00"};
  const data = {
    "/emergency/status":{now:"2026-12-18T09:00:00",interval:4},
    "/appointments":{content:[],totalElements:0},
    "/on-call":[shift],"/slots":[],"/on-call/gaps":[]
  };
  context.localNow = () => "2026-12-18T09:00:00";
  context.request = async path => data[path];
  let html = await context.loadEmergency();
  assert.match(html,/Dr. &lt;Test&gt;/);
  assert.match(html,/Record emergency visit/);
  data["/on-call"]=[];
  data["/on-call/gaps"]=[shift];
  html = await context.loadEmergency();
  assert.doesNotMatch(html,/Record emergency visit/);
  assert.match(html,/No obstetric doctor/);
  vm.runInContext('session={role:"PATIENT"}',context);
  data["/profile"]={role:"PATIENT",appointments:[{id:7,status:"BOOKED",scheduledAt:"2099-01-02T10:00:00"}]};
  html=await context.loadProfile();
  assert.match(html,/tel:112/);
  assert.match(html,/cancel:7/);
  data["/profile"].appointments[0].emergency=true;
  assert.doesNotMatch(await context.loadProfile(),/cancel:7/);
  data["/profile"].appointments=[
    {id:41,status:"BOOKED",scheduledAt:"2099-02-02T11:00:00",confirmed:true},
    {id:42,status:"CANCELLED",scheduledAt:"2099-02-02T12:00:00"},
    {id:43,status:"SHOWED",scheduledAt:"2026-01-01T09:00:00"},
    {id:44,status:"NO_SHOW",scheduledAt:"2026-01-02T09:00:00"}
  ];
  html=await context.loadPatientDashboard();
  assert.match(html,/Upcoming appointments \(1\)/);
  assert.match(html,/Appointment history \(3\)/);
  assert.match(html,/Appointment #41.*Confirmed.*Appointment history.*Appointment #42.*Cancelled.*Appointment #44.*Appointment #43/s);
  data["/profile"].appointments=[];
  html=await context.loadPatientDashboard();
  assert.doesNotMatch(html,/Appointment #41/);
  assert.match(html,/No upcoming appointments/);
  console.log("Emergency and patient UI checks passed");
}
check().catch(err=>{console.error(err);process.exitCode=1});
