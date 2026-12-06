use serde::Deserialize;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::Path;
use std::process::{Command, Stdio};
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

type Result<T> = std::result::Result<T, String>;
mod events;
use events::{open_route_event_socket, wait_for_route_event};

const HOME: &str = "/data/adb/honk-only";
const CORE: &str = "/data/adb/honk-only/bin/honk-core";
const CONFIG: &str = "/data/adb/honk-only/config.dae";
const DATA: &str = "/data/adb/honk-only/data";
const RUN: &str = "/data/adb/honk-only/run";
const LOG: &str = "/data/adb/honk-only/run/honk.log";
const PID: &str = "/data/adb/honk-only/run/honk.pid";
const MONITOR_PID: &str = "/data/adb/honk-only/run/honk-wifid.pid";
const SETTINGS: &str = "/data/adb/honk-only/run/state/service_control.json";

#[derive(Clone, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct Settings { enabled: bool, wifi: WifiSettings }
#[derive(Clone, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct WifiSettings {
    enabled: bool,
    connect_start: Rule,
    connect_stop: Rule,
    disconnect_start: Rule,
    disconnect_stop: Rule,
}
#[derive(Clone, Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct Rule { enabled: bool, ssids: Vec<String>, bssids: Vec<String> }
#[derive(Clone, Debug, PartialEq, Eq)]
struct Observation { connected: bool, ssid: Option<String>, bssid: Option<String>, iface: String }

fn output(program: &str, args: &[&str]) -> Option<String> {
    Command::new(program).args(args).output().ok()
        .filter(|o| o.status.success())
        .map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string())
        .filter(|s| !s.is_empty())
}
fn valid_ssid(s: &str) -> bool {
    let s=s.trim();
    !s.is_empty() && s!="unknown" && s!="<unknown ssid>" && s!="off/any"
}
fn normalize_bssid(s: &str) -> Option<String> {
    let compact:String=s.trim().chars().filter(|c| *c!=':' && *c!='-').collect();
    if compact.len()!=12 || !compact.bytes().all(|b| b.is_ascii_hexdigit()) { return None; }
    Some(compact.as_bytes().chunks(2).map(|p| String::from_utf8_lossy(p).to_ascii_lowercase()).collect::<Vec<_>>().join(":"))
}
fn parse_label(text:&str,label:&str)->Option<String>{
    let marker=format!("{label}:");
    for line in text.lines(){
        if let Some((_,v))=line.split_once(&marker){
            let v=v.trim().trim_matches('"').trim();
            if valid_ssid(v) { return Some(v.to_string()); }
        }
    }
    None
}
fn parse_bssid(text:&str)->Option<String>{
    for line in text.lines(){
        if let Some((_,v))=line.split_once("BSSID:"){
            let v=v.trim().split_whitespace().next().unwrap_or("");
            if let Some(n)=normalize_bssid(v){return Some(n);}
        }
    }
    None
}
fn is_wifi_iface(s:&str)->bool { s.starts_with("wlan")||s.starts_with("swlan")||s.starts_with("wifi") }
fn resolve_iface(status:Option<&str>)->String{
    if let Some(t)=status {
        for line in t.lines(){
            if let Some((_,rest))=line.split_once("iface="){
                let v:String=rest.chars().take_while(|c| c.is_ascii_alphanumeric()||*c=='_'||*c=='-').collect();
                if is_wifi_iface(&v){return v;}
            }
        }
    }
    if let Some(v)=output("getprop",&["wifi.interface"]){
        if is_wifi_iface(&v) && output("ip",&["link","show",&v]).is_some(){return v;}
    }
    if let Some(text)=output("ip",&["link"]){
        for line in text.lines(){
            if let Some((_,right))=line.trim().split_once(": "){
                let v=right.split_whitespace().next().unwrap_or("").split('@').next().unwrap_or("").trim_end_matches(':');
                if is_wifi_iface(v){return v.to_string();}
            }
        }
    }
    if let Some(text)=output("ip",&["route"]){
        for line in text.lines(){
            let fields:Vec<&str>=line.split_whitespace().collect();
            if fields.first()==Some(&"default"){
                if let Some(i)=fields.iter().position(|v|*v=="dev"){
                    if let Some(v)=fields.get(i+1){if is_wifi_iface(v){return (*v).to_string();}}
                }
            }
        }
    }
    "wlan0".into()
}
fn observe()->Observation{
    let status=output("cmd",&["wifi","status"]);
    let iface=resolve_iface(status.as_deref());
    let mut ssid=status.as_deref().and_then(|s|parse_label(s,"SSID"));
    let mut bssid=status.as_deref().and_then(parse_bssid);
    let mut link_connected=false;
    if ssid.is_none()||bssid.is_none()||!link_connected {
        if let Some(link)=output("iw",&["dev",&iface,"link"]){
            link_connected=link.lines().any(|l|l.trim().starts_with("Connected to "));
            if ssid.is_none(){ssid=parse_label(&link,"SSID");}
            if bssid.is_none(){
                bssid=link.lines().find_map(|l|l.trim().strip_prefix("Connected to ").and_then(|v|normalize_bssid(v.split_whitespace().next().unwrap_or(""))));
            }
        }
    }
    if ssid.is_none()||bssid.is_none()||!link_connected {
        if let Some(link)=output("iwconfig",&[&iface]){
            if ssid.is_none(){ssid=link.split("ESSID:").nth(1).map(|v|v.trim().trim_matches('"').to_string()).filter(|v|valid_ssid(v));}
            if bssid.is_none(){bssid=link.split("Access Point:").nth(1).and_then(|v|normalize_bssid(v.split_whitespace().next().unwrap_or("")));}
            link_connected=link.contains("Access Point:")&&!link.contains("Not-Associated");
        }
    }
    let status_connected=status.as_deref().map(|t|t.lines().any(|l|{
        let x=l.trim(); x.starts_with("Wifi is connected to ")||x.contains("Supplicant state: COMPLETED")
    })).unwrap_or(false);
    let legacy_ip_connected = if status.is_none() {
        output("ip",&["addr","show",&iface]).map(|text|text.lines().any(|line|{
            let line=line.trim();
            line.starts_with("inet ") || (line.starts_with("inet6 ") && line.contains(" scope global"))
        })).unwrap_or(false)
    } else { false };
    let identity=ssid.as_deref().map(valid_ssid).unwrap_or(false)||bssid.is_some();
    let connected=(identity&&(status_connected||link_connected))||legacy_ip_connected;
    Observation{connected,ssid:if connected{ssid}else{None},bssid:if connected{bssid}else{None},iface}
}
fn load_settings()->Settings{
    let mut settings=fs::read(SETTINGS).ok()
        .and_then(|b|serde_json::from_slice::<Settings>(&b).ok()).unwrap_or_default();
    if settings.wifi.connect_start.enabled && settings.wifi.connect_stop.enabled {
        settings.wifi.connect_start.enabled=false;
    }
    if settings.wifi.disconnect_start.enabled && settings.wifi.disconnect_stop.enabled {
        settings.wifi.disconnect_start.enabled=false;
    }
    settings
}
fn matches(rule:&Rule,obs:&Observation)->bool{
    if !rule.enabled{return false;}
    let has_filters=!rule.ssids.is_empty()||!rule.bssids.is_empty();
    if !has_filters{return true;}
    let ssid=obs.ssid.as_ref().map(|v|rule.ssids.iter().any(|x|x==v)).unwrap_or(false);
    let bssid=obs.bssid.as_ref().and_then(|v|normalize_bssid(v))
        .map(|v|rule.bssids.iter().filter_map(|x|normalize_bssid(x)).any(|x|x==v)).unwrap_or(false);
    ssid||bssid
}
fn process_matches(pid:&str)->bool{
    fs::read(format!("/proc/{pid}/cmdline")).ok()
        .map(|b|String::from_utf8_lossy(&b).contains(CORE)).unwrap_or(false)
}
fn core_running()->bool{
    fs::read_to_string(PID).ok().map(|p|process_matches(p.trim())).unwrap_or(false)
}
fn start_core(){
    if core_running(){return;}
    if !Path::new(CORE).is_file()||!Path::new(CONFIG).is_file(){log("auto-start skipped: core or config missing");return;}
    let _=fs::create_dir_all(RUN);
    let _=fs::create_dir_all(DATA);
    let file=match OpenOptions::new().create(true).append(true).open(LOG){Ok(f)=>f,Err(e)=>{log(&format!("open core log failed: {e}"));return;}};
    let stdout = match file.try_clone() { Ok(f) => f, Err(e) => { log(&format!("clone core log failed: {e}")); return; } };
    match Command::new(CORE).args(["-d",DATA,"-c",CONFIG,"--store","db"])
        .env("HONK_RUN_DIR",RUN).env("HONK_RECORD_ALWAYS","1")
        .env("SSL_CERT_DIR","/apex/com.android.conscrypt/cacerts")
        .current_dir(HOME).stdin(Stdio::null()).stdout(Stdio::from(stdout))
        .stderr(Stdio::from(file)).spawn(){
            Ok(child)=>{let _=fs::write(PID,child.id().to_string());log(&format!("Wi-Fi policy started Honk, pid={}",child.id()));}
            Err(e)=>log(&format!("auto-start failed: {e}")),
        }
}
fn stop_core(){
    let pid=match fs::read_to_string(PID){Ok(v)=>v.trim().to_string(),Err(_)=>return};
    if !process_matches(&pid){let _=fs::remove_file(PID);return;}
    if let Ok(p)=pid.parse::<i32>(){unsafe{libc::kill(p,libc::SIGTERM);}}
    for _ in 0..30{
        if !process_matches(&pid){let _=fs::remove_file(PID);log("Wi-Fi policy stopped Honk");return;}
        thread::sleep(Duration::from_millis(100));
    }
    if let Ok(p)=pid.parse::<i32>(){unsafe{libc::kill(p,libc::SIGKILL);}}
    let _=fs::remove_file(PID);
    log("Wi-Fi policy force-stopped Honk");
}
fn log(s:&str){
    let _=fs::create_dir_all(RUN);
    if let Ok(mut f)=OpenOptions::new().create(true).append(true).open(format!("{RUN}/honk-wifid.log")){
        let _=writeln!(f,"[honk-wifid] {s}");
    }
}
fn reconcile(previous:Option<&Observation>,current:&Observation){
    let settings=load_settings();
    if !settings.enabled||!settings.wifi.enabled{return;}
    let event=match previous{
        None=>if current.connected{matches(&settings.wifi.connect_start,current).then_some(true)
            .or_else(||matches(&settings.wifi.connect_stop,current).then_some(false))}else{settings.wifi.disconnect_start.enabled.then_some(true).or_else(||settings.wifi.disconnect_stop.enabled.then_some(false))},
        Some(old) if old.connected!=current.connected=>{
            if current.connected{matches(&settings.wifi.connect_start,current).then_some(true)
                .or_else(||matches(&settings.wifi.connect_stop,current).then_some(false))}
            else{settings.wifi.disconnect_start.enabled.then_some(true)
                .or_else(||settings.wifi.disconnect_stop.enabled.then_some(false))}
        },
        Some(old) if current.connected&&(old.ssid!=current.ssid||old.bssid!=current.bssid)=>{
            matches(&settings.wifi.connect_start,current).then_some(true)
                .or_else(||matches(&settings.wifi.connect_stop,current).then_some(false))
        },
        _=>None
    };
    match event{Some(true)=>start_core(),Some(false)=>stop_core(),None=>{}}
}
fn monitor(){
    log("monitor started");
    let (tx,rx)=mpsc::channel::<Result<()>>();
    let mut netlink_active=false;
    match open_route_event_socket(){
        Ok(mut socket)=>{
            netlink_active=true;
            let reader=tx.clone();
            let _=thread::Builder::new().name("route-netlink".into()).spawn(move||loop{
                match wait_for_route_event(&mut socket){
                    Ok(())=>if reader.send(Ok(())).is_err(){break;},
                    Err(err)=>{let _=reader.send(Err(err));break;}
                }
            });
        }
        Err(err)=>log(&format!("route netlink unavailable; polling fallback enabled: {err}")),
    }
    drop(tx);
    let mut previous:Option<Observation>=None;
    loop{
        if netlink_active{
            match rx.recv_timeout(Duration::from_secs(2)){
                Ok(Ok(()))=>{
                    let started=Instant::now();
                    loop{
                        match rx.recv_timeout(Duration::from_millis(600)){
                            Ok(Ok(())) if started.elapsed()<Duration::from_secs(2)=>continue,
                            Ok(Ok(()))=>break,
                            Ok(Err(err))=>{log(&format!("route netlink failed; polling fallback enabled: {err}"));netlink_active=false;break;}
                            Err(mpsc::RecvTimeoutError::Timeout)=>break,
                            Err(mpsc::RecvTimeoutError::Disconnected)=>{netlink_active=false;break;}
                        }
                    }
                }
                Ok(Err(err))=>{log(&format!("route netlink failed; polling fallback enabled: {err}"));netlink_active=false;}
                Err(mpsc::RecvTimeoutError::Timeout)=>{}
                Err(mpsc::RecvTimeoutError::Disconnected)=>netlink_active=false,
            }
        }else{
            thread::sleep(Duration::from_secs(2));
        }
        let current=observe();
        if previous.as_ref()!=Some(&current){
            reconcile(previous.as_ref(),&current);
            previous=Some(current);
        }
    }
}
fn main(){
    let _=fs::create_dir_all(RUN);
    let _=fs::write(MONITOR_PID,std::process::id().to_string());
    monitor();
}
