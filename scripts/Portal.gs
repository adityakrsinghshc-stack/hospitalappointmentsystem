function initializePortal() {
  const props = PropertiesService.getScriptProperties();
  if (!props.getProperty('RELAY_KEY')) {
    props.setProperty('RELAY_KEY', (Utilities.getUuid()+Utilities.getUuid()).replace(/-/g,''));
  }
  MailApp.getRemainingDailyQuota();
}

function doPost(e) {
  const result = value => ContentService.createTextOutput(value);
  try {
    if (!e || !e.postData || e.postData.contents.length > 60000) return result('invalid');
    const m = JSON.parse(e.postData.contents);
    const key = PropertiesService.getScriptProperties().getProperty('RELAY_KEY');
    if (!key || key.length < 48 || m.key !== key) return result('denied');
    if (!/^[^\s,;<>@]+@[^\s,;<>@]+\.[^\s,;<>@]+$/.test(m.to) ||
        typeof m.to !== 'string' || typeof m.text !== 'string' || !m.text ||
        !['Doctor appointment booked','Doctor appointment rescheduled','Doctor appointment cancelled','Appointment booked','Appointment reminder','Appointment rescheduled','Appointment cancelled',
          'Set up your Aarogya Sadan Hospital account','Obstetric on-call coverage alert','New waitlist request','Appointment confirmed'].includes(m.subject))
      return result('invalid');
    if (MailApp.getRemainingDailyQuota() < 1) return result('quota');
    const message = {to:m.to,subject:m.subject,body:m.text,name:'Aarogya Sadan'};
    if (m.html) message.htmlBody=m.html;
    MailApp.sendEmail(message);
    return result('sent');
  } catch (_) { return result('failed'); }
}

function checkDueVisits() {
  const props=PropertiesService.getScriptProperties();
  const url=props.getProperty('PORTAL_URL');
  const key=props.getProperty('RELAY_KEY');
  if (!key || key.length<48 || !/^https:\/\/[a-z0-9-]+\.onrender\.com$/.test(url))
    throw Error('Check PORTAL_URL and RELAY_KEY');
  const response=UrlFetchApp.fetch(url+'/api/jobs/due',{
    method:'post',headers:{'X-Portal-Key':key},followRedirects:false,muteHttpExceptions:true
  });
  if(response.getResponseCode()!==200) throw Error('Portal unavailable. HTTP '+response.getResponseCode());
  const report=JSON.parse(response.getContentText());
  if(report.failed) throw Error('Some reminders failed. Check mail quota and deployment.');
}

function installHourlyCheck() {
  checkDueVisits();
  ScriptApp.getProjectTriggers().filter(t=>t.getHandlerFunction()==='checkDueVisits')
    .forEach(t=>ScriptApp.deleteTrigger(t));
  ScriptApp.newTrigger('checkDueVisits').timeBased().everyHours(1).create();
}
