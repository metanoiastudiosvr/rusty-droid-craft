//! Multi-version Minecraft support (`26.3` -> `26.4` -> `26.4.1` [bundled] -> future) and
//! pluggable per-version Android native engine registry for Rusty Droid Craft.
//!
//! - Filters Mojang's `version_manifest_v2.json` to the `26.3+` lineage (skipping pre-`26.3`
//!   legacy releases while remaining open to `26.4.1` and every future `26.x`/`27.x`+ release).
//! - Keeps per-version resources (`.local/horizon-client/<version>/`) and pluggable Android
//!   native engine modules (`files/engines/<version>/libhorizon_android.so`) isolated on disk.
//! - Supports one-tap downloading + ELF/SHA-256 verification of `engine-<version>-<abi>.so`
//!   assets from `metanoiastudiosvr/rusty-droid-craft` GitHub Releases and writes
//!   `files/selected-engine.txt` for `GameActivity` + `EngineModules.java`.

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    cmp::Ordering,
    collections::HashMap,
    fs,
    io::{Read, Write},
    path::{Path, PathBuf},
    time::Duration,
};

/// The Minecraft version whose native Rust engine (`26.4.1`) is bundled directly in this APK.
pub const BUNDLED_ENGINE_VERSION: &str = horizon_platform::version::VANILLA_VERSION;

/// Special profile version selector that automatically tracks Mojang's newest release (`26.3+`).
pub const LATEST_RELEASE_ID: &str = "latest";

/// Official Mojang Piston Meta v2 version manifest endpoint.
pub const MOJANG_MANIFEST_URL: &str =
    "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

/// GitHub Releases API endpoint for Rusty Droid Craft pluggable engine modules (`engine-<ver>-<abi>.so`).
pub const GITHUB_RELEASES_API: &str =
    "https://api.github.com/repos/metanoiastudiosvr/rusty-droid-craft/releases";

/// Shared library filename expected inside `files/engines/<version>/` on Android.
pub const ENGINE_LIBRARY_NAME: &str = "libhorizon_android.so";

/// Selection handoff file written inside Android `files/` and read by `GameActivity` + `EngineModules.java`.
pub const SELECTED_ENGINE_FILE: &str = "selected-engine.txt";

/// Cached filtered Mojang version manifest in the launcher data directory.
pub const MANIFEST_CACHE_FILE: &str = "rdc-version-manifest.json";

/// Crash-recovery notice written by `EngineModules.java` if an external engine module falls back.
pub const ENGINE_NOTICE_FILE: &str = "notice";

const REQUEST_TIMEOUT: Duration = Duration::from_secs(10);
const DOWNLOAD_TIMEOUT: Duration = Duration::from_secs(120);
const USER_AGENT: &str =
    "RustyDroidCraft/1.0 (https://github.com/metanoiastudiosvr/rusty-droid-craft)";

/// Release maturity stage within a drop-year version (ordered lowest to highest).
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum ReleaseStage {
    Snapshot(u32),
    PreRelease(u32),
    ReleaseCandidate(u32),
    Release,
}

/// Comparable key for Minecraft's 2026+ drop-year versioning (`26.3`, `26.4`, `26.4.1`,
/// `26.4.1-rc-4`, `27.0`, ...).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct McVersionKey {
    pub major: u32,
    pub minor: u32,
    pub patch: u32,
    pub stage: ReleaseStage,
}

impl Ord for McVersionKey {
    fn cmp(&self, other: &Self) -> Ordering {
        (self.major, self.minor, self.patch, self.stage).cmp(&(
            other.major,
            other.minor,
            other.patch,
            other.stage,
        ))
    }
}

impl PartialOrd for McVersionKey {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

impl McVersionKey {
    pub fn parse(id: &str) -> Option<Self> {
        let trimmed = id.trim();
        if trimmed.is_empty() {
            return None;
        }
        let (base, suffix) = match trimmed.split_once('-') {
            Some((b, s)) => (b, Some(s)),
            None => (trimmed, None),
        };
        let mut parts = base.split('.');
        let major: u32 = parts.next()?.parse().ok()?;
        let minor: u32 = parts.next()?.parse().ok()?;
        let patch: u32 = match parts.next() {
            Some(p) => p.parse().ok()?,
            None => 0,
        };
        if parts.next().is_some() {
            return None;
        }
        let stage = match suffix {
            None => ReleaseStage::Release,
            Some(s) => {
                if let Some(n) = s
                    .strip_prefix("snapshot-")
                    .or_else(|| s.strip_prefix("snapshot"))
                {
                    ReleaseStage::Snapshot(n.parse().ok()?)
                } else if let Some(n) = s.strip_prefix("pre-").or_else(|| s.strip_prefix("pre")) {
                    ReleaseStage::PreRelease(n.parse().ok()?)
                } else if let Some(n) = s.strip_prefix("rc-").or_else(|| s.strip_prefix("rc")) {
                    ReleaseStage::ReleaseCandidate(n.parse().ok()?)
                } else {
                    return None;
                }
            }
        };
        Some(Self {
            major,
            minor,
            patch,
            stage,
        })
    }

    pub fn is_supported_lineage(self) -> bool {
        self.major > 26 || (self.major == 26 && self.minor >= 3)
    }
}

/// Returns `true` for `26.3`, `26.4`, `26.4.1`, and all future `26.x`/`27.x`+ drops (skipping pre-`26.3`).
pub fn is_supported_lineage(id: &str) -> bool {
    McVersionKey::parse(id).is_some_and(McVersionKey::is_supported_lineage)
}

/// Rejects unsafe path segments before touching `engines/<version>/` or `.local/horizon-client/<version>/`.
pub fn validate_version_segment(version: &str) -> Result<(), String> {
    let trimmed = version.trim();
    if trimmed.is_empty()
        || trimmed.starts_with('.')
        || trimmed.contains('/')
        || trimmed.contains('\\')
        || trimmed.contains("..")
        || !trimmed
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'_'))
    {
        return Err(format!("Invalid Minecraft version identifier: {version:?}"));
    }
    Ok(())
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum VersionKind {
    Release,
    Snapshot,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct VersionEntry {
    pub id: String,
    pub kind: VersionKind,
    pub url: String,
    pub release_time: String,
    pub sha1: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub protocol_version: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub data_version: Option<i32>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct VersionManifest {
    pub latest_release: String,
    pub latest_snapshot: String,
    pub versions: Vec<VersionEntry>,
    #[serde(default)]
    pub fetched_from_network: bool,
}

impl VersionManifest {
    pub fn find(&self, id: &str) -> Option<&VersionEntry> {
        self.versions.iter().find(|v| v.id == id)
    }

    pub fn visible(&self, include_snapshots: bool) -> Vec<&VersionEntry> {
        self.versions
            .iter()
            .filter(|v| include_snapshots || v.kind == VersionKind::Release)
            .collect()
    }
}

/// Curated offline fallback seeded with verified Mojang metadata for `26.4.1` (bundled native),
/// `26.4`, and `26.3`.
pub fn builtin_manifest() -> VersionManifest {
    VersionManifest {
        latest_release: BUNDLED_ENGINE_VERSION.into(),
        latest_snapshot: BUNDLED_ENGINE_VERSION.into(),
        versions: vec![
            VersionEntry {
                id: BUNDLED_ENGINE_VERSION.into(),
                kind: VersionKind::Release,
                url: "https://piston-meta.mojang.com/v1/packages/9e644161ef390571bf01f72f722d6a428aedbbfd/26.4.1.json".into(),
                release_time: "2026-12-17T14:36:40+00:00".into(),
                sha1: "9e644161ef390571bf01f72f722d6a428aedbbfd".into(),
                protocol_version: Some(horizon_platform::version::PROTOCOL_VERSION),
                data_version: Some(horizon_platform::version::DATA_VERSION),
            },
            VersionEntry {
                id: "26.4".into(),
                kind: VersionKind::Release,
                url: "https://piston-meta.mojang.com/v1/packages/f0190f5f04fb8e549dbb7daff8a58763d07aba77/26.4.json".into(),
                release_time: "2026-12-08T09:55:40+00:00".into(),
                sha1: "f0190f5f04fb8e549dbb7daff8a58763d07aba77".into(),
                protocol_version: Some(778),
                data_version: Some(5130),
            },
            VersionEntry {
                id: "26.3".into(),
                kind: VersionKind::Release,
                url: "https://piston-meta.mojang.com/v1/packages/8696584e8d2da5726487597e6c5777480387ec22/26.3.json".into(),
                release_time: "2026-09-15T11:20:48+00:00".into(),
                sha1: "8696584e8d2da5726487597e6c5777480387ec22".into(),
                protocol_version: Some(777),
                data_version: Some(5023),
            },
        ],
        fetched_from_network: false,
    }
}

#[derive(Deserialize)]
struct RawMojangManifest {
    latest: RawMojangLatest,
    versions: Vec<RawMojangVersion>,
}

#[derive(Deserialize)]
struct RawMojangLatest {
    release: String,
    snapshot: String,
}

#[derive(Deserialize)]
struct RawMojangVersion {
    id: String,
    #[serde(rename = "type")]
    kind: String,
    url: String,
    #[serde(rename = "releaseTime")]
    release_time: String,
    #[serde(default)]
    sha1: String,
}

pub fn parse_mojang_manifest_json(
    json: &str,
    fetched_from_network: bool,
) -> Result<VersionManifest, String> {
    let raw: RawMojangManifest =
        serde_json::from_str(json).map_err(|e| format!("Invalid Mojang version manifest: {e}"))?;
    let builtin = builtin_manifest();
    let known: HashMap<&str, &VersionEntry> = builtin
        .versions
        .iter()
        .map(|entry| (entry.id.as_str(), entry))
        .collect();

    let mut versions: Vec<VersionEntry> = raw
        .versions
        .into_iter()
        .filter_map(|v| {
            let kind = match v.kind.as_str() {
                "release" => VersionKind::Release,
                "snapshot" => VersionKind::Snapshot,
                _ => return None,
            };
            if !is_supported_lineage(&v.id) {
                return None;
            }
            let hint = known.get(v.id.as_str());
            Some(VersionEntry {
                id: v.id,
                kind,
                url: v.url,
                release_time: v.release_time,
                sha1: v.sha1,
                protocol_version: hint.and_then(|h| h.protocol_version),
                data_version: hint.and_then(|h| h.data_version),
            })
        })
        .collect();

    if !versions.iter().any(|v| v.id == BUNDLED_ENGINE_VERSION) {
        if let Some(bundled) = builtin
            .versions
            .iter()
            .find(|v| v.id == BUNDLED_ENGINE_VERSION)
        {
            versions.push(bundled.clone());
        }
    }

    versions.sort_by(|a, b| {
        McVersionKey::parse(&b.id)
            .cmp(&McVersionKey::parse(&a.id))
            .then_with(|| b.id.cmp(&a.id))
    });
    versions.dedup_by(|a, b| a.id == b.id);

    let latest_release = if is_supported_lineage(&raw.latest.release) {
        raw.latest.release
    } else {
        versions
            .iter()
            .find(|v| v.kind == VersionKind::Release)
            .map(|v| v.id.clone())
            .unwrap_or_else(|| BUNDLED_ENGINE_VERSION.into())
    };
    let latest_snapshot = if is_supported_lineage(&raw.latest.snapshot) {
        raw.latest.snapshot
    } else {
        versions
            .first()
            .map(|v| v.id.clone())
            .unwrap_or_else(|| latest_release.clone())
    };

    Ok(VersionManifest {
        latest_release,
        latest_snapshot,
        versions,
        fetched_from_network,
    })
}

pub fn load_cached_or_builtin(home: &Path) -> VersionManifest {
    let path = home.join(MANIFEST_CACHE_FILE);
    if let Ok(bytes) = fs::read(&path) {
        if let Ok(mut manifest) = serde_json::from_slice::<VersionManifest>(&bytes) {
            if !manifest.versions.is_empty() {
                manifest.fetched_from_network = false;
                return manifest;
            }
        }
    }
    builtin_manifest()
}

pub fn fetch_live_manifest(home: &Path) -> Result<VersionManifest, String> {
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(REQUEST_TIMEOUT)
        .timeout_read(REQUEST_TIMEOUT)
        .user_agent(USER_AGENT)
        .build();
    let body = agent
        .get(MOJANG_MANIFEST_URL)
        .call()
        .map_err(|e| format!("Could not reach Mojang version manifest: {e}"))?
        .into_string()
        .map_err(|e| format!("Could not read Mojang version manifest: {e}"))?;
    let manifest = parse_mojang_manifest_json(&body, true)?;
    let _ = save_cached_manifest(home, &manifest);
    Ok(manifest)
}

fn save_cached_manifest(home: &Path, manifest: &VersionManifest) -> Result<(), String> {
    fs::create_dir_all(home).map_err(|e| e.to_string())?;
    let part = home.join(format!("{MANIFEST_CACHE_FILE}.partial"));
    let target = home.join(MANIFEST_CACHE_FILE);
    let data = serde_json::to_vec_pretty(manifest).map_err(|e| e.to_string())?;
    fs::write(&part, data).map_err(|e| e.to_string())?;
    fs::rename(&part, &target).map_err(|e| e.to_string())
}

pub fn resolve_version_id(selection: &str, manifest: &VersionManifest) -> String {
    let trimmed = selection.trim();
    if trimmed.is_empty() {
        return BUNDLED_ENGINE_VERSION.into();
    }
    if trimmed.eq_ignore_ascii_case(LATEST_RELEASE_ID) {
        return manifest.latest_release.clone();
    }
    trimmed.to_owned()
}

pub fn current_android_abi() -> &'static str {
    #[cfg(target_arch = "aarch64")]
    {
        "arm64-v8a"
    }
    #[cfg(target_arch = "arm")]
    {
        "armeabi-v7a"
    }
    #[cfg(target_arch = "x86_64")]
    {
        "x86_64"
    }
    #[cfg(target_arch = "x86")]
    {
        "x86"
    }
    #[cfg(not(any(
        target_arch = "aarch64",
        target_arch = "arm",
        target_arch = "x86_64",
        target_arch = "x86"
    )))]
    {
        "arm64-v8a"
    }
}

pub fn version_resources_dir(home: &Path, version: &str) -> PathBuf {
    home.join(".local").join("horizon-client").join(version)
}

pub fn engines_root(private_home: &Path) -> PathBuf {
    private_home.join("engines")
}

pub fn engine_dir(private_home: &Path, version: &str) -> PathBuf {
    engines_root(private_home).join(version)
}

pub fn engine_library_path(private_home: &Path, version: &str) -> PathBuf {
    engine_dir(private_home, version).join(ENGINE_LIBRARY_NAME)
}

pub fn prepare_version_isolation(
    home: &Path,
    private_home: &Path,
    version: &str,
) -> Result<(), String> {
    validate_version_segment(version)?;
    fs::create_dir_all(version_resources_dir(home, version))
        .map_err(|e| format!("Could not create version resources folder: {e}"))?;
    fs::create_dir_all(engine_dir(private_home, version))
        .map_err(|e| format!("Could not create version engine folder: {e}"))?;
    Ok(())
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct RemoteEngineModule {
    pub version: String,
    pub abi: String,
    pub download_url: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sha256: Option<String>,
    pub size: u64,
    pub release_tag: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum EngineStatus {
    /// Compiled directly into this APK (`26.4.1`).
    BundledNative,
    /// Verified external engine module installed in `files/engines/<version>/libhorizon_android.so`.
    InstalledEngine(PathBuf),
    /// Published on Rusty Droid Craft Releases, ready for one-tap download.
    DownloadableEngine(RemoteEngineModule),
    /// Known in Mojang's manifest (`26.3+` -> future); awaiting a pluggable native engine module.
    AwaitingEnginePort,
}

impl EngineStatus {
    pub fn is_runnable(&self) -> bool {
        matches!(self, Self::BundledNative | Self::InstalledEngine(_))
    }

    pub fn badge(&self) -> &'static str {
        match self {
            Self::BundledNative => "Bundled Native",
            Self::InstalledEngine(_) => "Engine Installed",
            Self::DownloadableEngine(_) => "Download Engine",
            Self::AwaitingEnginePort => "Engine Pending",
        }
    }
}

pub fn engine_status(
    private_home: &Path,
    version: &str,
    remote_modules: &[RemoteEngineModule],
) -> EngineStatus {
    if validate_version_segment(version).is_ok() {
        let external = engine_library_path(private_home, version);
        if external.is_file() {
            return EngineStatus::InstalledEngine(external);
        }
    }
    if version == BUNDLED_ENGINE_VERSION {
        return EngineStatus::BundledNative;
    }
    if let Some(module) = remote_modules.iter().find(|m| m.version == version) {
        return EngineStatus::DownloadableEngine(module.clone());
    }
    EngineStatus::AwaitingEnginePort
}

pub fn parse_engine_asset_name(name: &str) -> Option<(String, String)> {
    let stem = name.strip_prefix("engine-")?.strip_suffix(".so")?;
    for abi in ["arm64-v8a", "armeabi-v7a", "x86_64", "x86"] {
        let suffix = format!("-{abi}");
        if let Some(version) = stem.strip_suffix(&suffix) {
            if is_supported_lineage(version) && validate_version_segment(version).is_ok() {
                return Some((version.to_owned(), abi.to_owned()));
            }
        }
    }
    None
}

#[derive(Deserialize)]
struct GithubRelease {
    tag_name: String,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    assets: Vec<GithubAsset>,
}

#[derive(Deserialize)]
struct GithubAsset {
    name: String,
    browser_download_url: String,
    #[serde(default)]
    size: u64,
    #[serde(default)]
    digest: Option<String>,
}

pub fn parse_github_releases_for_engines(
    json: &str,
    abi: &str,
) -> Result<Vec<RemoteEngineModule>, String> {
    let releases: Vec<GithubRelease> =
        serde_json::from_str(json).map_err(|e| format!("Invalid GitHub releases JSON: {e}"))?;
    let mut by_version: HashMap<String, RemoteEngineModule> = HashMap::new();
    for release in releases {
        if release.draft {
            continue;
        }
        for asset in release.assets {
            let Some((version, asset_abi)) = parse_engine_asset_name(&asset.name) else {
                continue;
            };
            if asset_abi != abi || by_version.contains_key(&version) {
                continue;
            }
            let sha256 = asset.digest.as_deref().and_then(|d| {
                d.strip_prefix("sha256:")
                    .or(Some(d))
                    .map(|s| s.trim().to_ascii_lowercase())
                    .filter(|s| s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit()))
            });
            by_version.insert(
                version.clone(),
                RemoteEngineModule {
                    version,
                    abi: asset_abi,
                    download_url: asset.browser_download_url,
                    sha256,
                    size: asset.size,
                    release_tag: release.tag_name.clone(),
                },
            );
        }
    }
    let mut modules: Vec<_> = by_version.into_values().collect();
    modules.sort_by(|a, b| {
        McVersionKey::parse(&b.version)
            .cmp(&McVersionKey::parse(&a.version))
            .then_with(|| b.version.cmp(&a.version))
    });
    Ok(modules)
}

pub fn fetch_remote_engine_modules(abi: &str) -> Result<Vec<RemoteEngineModule>, String> {
    let agent = ureq::AgentBuilder::new()
        .timeout_connect(REQUEST_TIMEOUT)
        .timeout_read(REQUEST_TIMEOUT)
        .user_agent(USER_AGENT)
        .build();
    let body = agent
        .get(GITHUB_RELEASES_API)
        .set("Accept", "application/vnd.github+json")
        .call()
        .map_err(|e| format!("Could not query Rusty Droid Craft engine releases: {e}"))?
        .into_string()
        .map_err(|e| format!("Could not read engine releases response: {e}"))?;
    parse_github_releases_for_engines(&body, abi)
}

pub fn install_engine_module(
    private_home: &Path,
    module: &RemoteEngineModule,
) -> Result<PathBuf, String> {
    validate_version_segment(&module.version)?;
    let dir = engine_dir(private_home, &module.version);
    fs::create_dir_all(&dir).map_err(|e| format!("Could not create engine directory: {e}"))?;
    let part = dir.join(format!("{ENGINE_LIBRARY_NAME}.partial"));
    let target = dir.join(ENGINE_LIBRARY_NAME);

    let agent = ureq::AgentBuilder::new()
        .timeout_connect(REQUEST_TIMEOUT)
        .timeout_read(DOWNLOAD_TIMEOUT)
        .user_agent(USER_AGENT)
        .build();
    let response = agent
        .get(&module.download_url)
        .call()
        .map_err(|e| format!("Engine download failed: {e}"))?;
    let mut reader = response.into_reader();
    let mut out = fs::File::create(&part)
        .map_err(|e| format!("Could not create partial engine file: {e}"))?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    let mut first_four = [0u8; 4];
    let mut total: usize = 0;

    loop {
        let n = reader
            .read(&mut buf)
            .map_err(|e| format!("Error reading engine download: {e}"))?;
        if n == 0 {
            break;
        }
        if total < 4 {
            let take = (4 - total).min(n);
            first_four[total..total + take].copy_from_slice(&buf[..take]);
        }
        total += n;
        hasher.update(&buf[..n]);
        out.write_all(&buf[..n])
            .map_err(|e| format!("Error writing engine file: {e}"))?;
    }
    out.flush().map_err(|e| e.to_string())?;
    drop(out);

    if total < 64 || &first_four != b"\x7fELF" {
        let _ = fs::remove_file(&part);
        return Err("Downloaded engine module is not a valid Android ELF shared library.".into());
    }

    let digest_hex = format!("{:x}", hasher.finalize());
    if let Some(expected) = &module.sha256 {
        if !digest_hex.eq_ignore_ascii_case(expected) {
            let _ = fs::remove_file(&part);
            return Err(format!(
                "Engine SHA-256 mismatch (expected {expected}, got {digest_hex})."
            ));
        }
    }

    fs::rename(&part, &target).map_err(|e| format!("Could not finalize engine library: {e}"))?;
    let _ = fs::remove_file(engines_root(private_home).join("starts"));
    Ok(target)
}

pub fn write_selected_engine(
    private_home: &Path,
    version: &str,
    engine_so: Option<&Path>,
) -> Result<(), String> {
    validate_version_segment(version)?;
    fs::create_dir_all(private_home).map_err(|e| e.to_string())?;
    let rel = match engine_so {
        Some(path) => {
            let root = engines_root(private_home);
            let stripped = path.strip_prefix(&root).map_err(|_| {
                format!(
                    "External engine path {} must live inside {}",
                    path.display(),
                    root.display()
                )
            })?;
            stripped.to_string_lossy().replace('\\', "/")
        }
        None => String::new(),
    };
    let content = format!("{version}\n{rel}\n");
    let target = private_home.join(SELECTED_ENGINE_FILE);
    let part = private_home.join(format!("{SELECTED_ENGINE_FILE}.partial"));
    fs::write(&part, content).map_err(|e| format!("Could not write selected-engine file: {e}"))?;
    fs::rename(&part, &target).map_err(|e| format!("Could not commit selected-engine file: {e}"))
}

pub fn read_selected_engine(private_home: &Path) -> Option<(String, Option<String>)> {
    let raw = fs::read_to_string(private_home.join(SELECTED_ENGINE_FILE)).ok()?;
    let mut lines = raw.lines();
    let version = lines.next()?.trim().to_owned();
    if version.is_empty() || validate_version_segment(&version).is_err() {
        return None;
    }
    let rel = lines
        .next()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToOwned::to_owned);
    Some((version, rel))
}

pub fn take_engine_notice(private_home: &Path) -> Option<String> {
    let path = engines_root(private_home).join(ENGINE_NOTICE_FILE);
    let text = fs::read_to_string(&path).ok()?;
    let _ = fs::remove_file(&path);
    let trimmed = text.trim();
    (!trimmed.is_empty()).then(|| trimmed.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "rdc-horizon-engines-{tag}-{}-{}",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn bundled_engine_is_26_4_1_and_lineage_tracks_26_3_to_future() {
        assert_eq!(BUNDLED_ENGINE_VERSION, "26.4.1");
        assert!(!is_supported_lineage("1.21.11"));
        assert!(!is_supported_lineage("26.2"));
        assert!(is_supported_lineage("26.3"));
        assert!(is_supported_lineage("26.4"));
        assert!(is_supported_lineage("26.4.1"));
        assert!(is_supported_lineage("26.5"));
        assert!(is_supported_lineage("27.0"));
        assert!(
            McVersionKey::parse("26.3").unwrap() < McVersionKey::parse("26.4.1").unwrap()
        );
        assert!(
            McVersionKey::parse("26.4.1").unwrap() < McVersionKey::parse("27.0").unwrap()
        );
    }

    #[test]
    fn parses_mojang_manifest_and_pluggable_engine_isolation() {
        let sample = r#"{
            "latest": { "release": "27.1", "snapshot": "27.2-snapshot-1" },
            "versions": [
                { "id": "27.2-snapshot-1", "type": "snapshot", "url": "https://example/27.2s1.json", "releaseTime": "2027-03-01T00:00:00+00:00", "sha1": "aaa" },
                { "id": "27.1", "type": "release", "url": "https://example/27.1.json", "releaseTime": "2027-02-01T00:00:00+00:00", "sha1": "bbb" },
                { "id": "26.4.1", "type": "release", "url": "https://example/26.4.1.json", "releaseTime": "2026-12-17T14:36:40+00:00", "sha1": "ccc" },
                { "id": "26.3", "type": "release", "url": "https://example/26.3.json", "releaseTime": "2026-09-15T11:20:48+00:00", "sha1": "ddd" },
                { "id": "26.2", "type": "release", "url": "https://example/26.2.json", "releaseTime": "2026-06-01T00:00:00+00:00", "sha1": "eee" }
            ]
        }"#;
        let manifest = parse_mojang_manifest_json(sample, true).unwrap();
        let ids: Vec<&str> = manifest.versions.iter().map(|v| v.id.as_str()).collect();
        assert_eq!(ids, vec!["27.2-snapshot-1", "27.1", "26.4.1", "26.3"]);
        assert_eq!(resolve_version_id(LATEST_RELEASE_ID, &manifest), "27.1");

        let home = temp_dir("home");
        let private = temp_dir("private");
        prepare_version_isolation(&home, &private, "27.1").unwrap();
        assert_eq!(
            engine_status(&private, "26.4.1", &[]),
            EngineStatus::BundledNative
        );
        assert_eq!(
            engine_status(&private, "27.1", &[]),
            EngineStatus::AwaitingEnginePort
        );
        let so_path = engine_library_path(&private, "27.1");
        fs::write(&so_path, b"\x7fELFdummy").unwrap();
        assert_eq!(
            engine_status(&private, "27.1", &[]),
            EngineStatus::InstalledEngine(so_path.clone())
        );
        write_selected_engine(&private, "27.1", Some(&so_path)).unwrap();
        assert_eq!(
            read_selected_engine(&private),
            Some(("27.1".into(), Some("27.1/libhorizon_android.so".into())))
        );
        let _ = fs::remove_dir_all(&home);
        let _ = fs::remove_dir_all(&private);
    }
}
