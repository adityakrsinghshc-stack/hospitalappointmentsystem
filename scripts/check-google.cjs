const assert=require('node:assert/strict'), vm=require('node:vm'),fs=require('node:fs');
const properties={PORTAL_URL:'https://sample.onrender.com'}, sent=[];
const ctx=vm.createContext({
 PropertiesService:{getScriptProperties:()=>({getProperty:k=>properties[k],setProperty:(k,v)=>properties[k]=v})},
 Utilities:{getUuid:()=>'a'.repeat(32)},ContentService:{createTextOutput:s=>s},
 MailApp:{getRemainingDailyQuota:()=>5,sendEmail:m=>sent.push(m)},
 UrlFetchApp:{fetch:(url,opts)=>{
  assert.equal(url,properties.PORTAL_URL+'/api/jobs/due');
  assert.equal(opts.headers['X-Portal-Key'],properties.RELAY_KEY);
  return {getResponseCode:()=>200,getContentText:()=>'{"failed":0}'}
 }}
});
vm.runInContext(fs.readFileSync('scripts/Portal.gs','utf8'),ctx);
ctx.initializePortal();
const post=m=>ctx.doPost({postData:{contents:JSON.stringify(m)}});
const m={to:'sample@example.test',subject:'Appointment booked',text:'test'};
assert.equal(post(m),'denied');
m.key=properties.RELAY_KEY;
assert.equal(post({...m,to:'a@b.org,c@d.org'}),'invalid');
assert.equal(post(m),'sent');
assert.equal(sent.length,1);
ctx.checkDueVisits();
console.log('Mock Google sender and scheduler checks passed');
