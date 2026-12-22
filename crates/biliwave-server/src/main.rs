//! BiliWave 本地服务独立可执行入口（独立冒烟测试用）。
//!
//! 支持参数：`--port <端口>`、`--web-dir <前端目录>`、`--data-dir <数据目录>`、`--no-auth`。
//! 日志不打印会话令牌与任何凭据。

use std::path::PathBuf;
use std::process::ExitCode;

use biliwave_server::{start_server, ServerConfig, SessionToken};

#[tokio::main]
async fn main() -> ExitCode {
    match run().await {
        Ok(()) => ExitCode::SUCCESS,
        Err(message) => {
            eprintln!("启动失败：{message}");
            ExitCode::FAILURE
        }
    }
}

async fn run() -> Result<(), String> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let mut port: u16 = 18790;
    let mut web_dir = PathBuf::from("web");
    let mut data_dir = PathBuf::from("data");
    let mut no_auth = false;

    let mut index = 0;
    while index < args.len() {
        match args[index].as_str() {
            "--port" => {
                index += 1;
                let Some(value) = args.get(index) else {
                    return Err("--port 缺少端口值".to_string());
                };
                port = value
                    .parse::<u16>()
                    .map_err(|_| format!("无效端口：{value}"))?;
            }
            "--web-dir" => {
                index += 1;
                let Some(value) = args.get(index) else {
                    return Err("--web-dir 缺少目录路径".to_string());
                };
                web_dir = PathBuf::from(value);
            }
            "--data-dir" => {
                index += 1;
                let Some(value) = args.get(index) else {
                    return Err("--data-dir 缺少目录路径".to_string());
                };
                data_dir = PathBuf::from(value);
            }
            "--no-auth" => {
                no_auth = true;
            }
            "--help" | "-h" => {
                println!(
                    "用法：biliwave-server [--port <端口>] [--web-dir <目录>] [--data-dir <目录>] [--no-auth]"
                );
                return Ok(());
            }
            other => return Err(format!("未知参数：{other}")),
        }
        index += 1;
    }

    let token = SessionToken::generate().map_err(|err| err.to_string())?;
    let bind_addr = format!("127.0.0.1:{port}")
        .parse()
        .map_err(|err| format!("无效监听地址：{err}"))?;
    let config = ServerConfig::new(token)
        .with_bind_addr(bind_addr)
        .with_auth_required(!no_auth)
        .with_web_dir(web_dir)
        .with_app_paths(ServerConfig::portable_app_paths(data_dir));
    let handle = start_server(config).await.map_err(|err| err.to_string())?;
    println!("BiliWave 本地服务已启动：{}", handle.base_url());
    if no_auth {
        println!("当前已关闭会话令牌鉴权（仅用于本地冒烟测试）");
    }
    let _ = tokio::signal::ctrl_c().await;
    handle.shutdown().await.map_err(|err| err.to_string())?;
    Ok(())
}
