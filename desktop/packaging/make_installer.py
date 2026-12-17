"""Generate and build the real Windows installer (MSI) for VSP Desktop.

Usage:
    python desktop/packaging/make_installer.py

Requires the self-contained publish output at desktop/publish/win-x64 and the
WiX 5 tool installed at desktop/tools/wix.exe (see README in this folder).
"""
from __future__ import annotations

import hashlib
import json
import subprocess
import uuid
import xml.etree.ElementTree as ET
from pathlib import Path

HERE = Path(__file__).resolve().parent
DESKTOP = HERE.parent
ROOT = DESKTOP.parent
PUBLISH = DESKTOP / "publish" / "win-x64"
WIX = DESKTOP / "tools" / "wix.exe"
OUT = DESKTOP / "dist"
WXS = HERE / "VSPDesktop.wxs"

# 版本号单一来源：仓库根目录 version.json
VERSIONS = json.loads((ROOT / "version.json").read_text(encoding="utf-8"))
DESKTOP_VERSION = VERSIONS["desktop"]["version"]
VERSION = DESKTOP_VERSION + ".0"
DESKTOP_TAG = VERSIONS["tagPrefix"]["desktop"] + DESKTOP_VERSION
UPGRADE_CODE = "A0A1D4B2-7D6C-4B8E-9F35-1234567890AB"
NS = "http://wixtoolset.org/schemas/v4/wxs"
UI_NS = "http://wixtoolset.org/schemas/v4/wxs/ui"
ET.register_namespace("", NS)
ET.register_namespace("ui", UI_NS)

EXCLUDED_SUFFIXES = (".pdb",)
EXCLUDED_PARTS = ("\\__pycache__", "\\.git")

# LibVLC ships every optional module. The desktop app only plays local/HTTP
# media and exports a clip (std -> file -> mp4), so the protocols and outputs
# below are never exposed. Keeping them out saves ~34 MB before cab compression.
EXCLUDED_FILES = {
    "\\libvlc\\win-x64\\libvlc.lib",
    "\\libvlc\\win-x64\\libvlccore.lib",
    "\\libvlc\\win-x64\\plugins\\access\\libaccess_srt_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\access\\librist_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\access\\libdcp_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\access\\liblibbluray_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\access\\libbluray-awt-j2se-1.4.1.jar",
    "\\libvlc\\win-x64\\plugins\\access\\libbluray-j2se-1.4.1.jar",
    "\\libvlc\\win-x64\\plugins\\access\\libcdda_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\access\\libdtv_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\access_output\\libaccess_output_srt_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\access_output\\libaccess_output_rist_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\stream_out\\libstream_out_chromecast_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\stream_out\\libstream_out_chromaprint_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\video_output\\libcaca_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\codec\\libzvbi_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\codec\\libaom_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\codec\\libx26410b_plugin.dll",
    "\\libvlc\\win-x64\\plugins\\demux\\libgme_plugin.dll",
}
EXCLUDED_DIRS = (
    "\\libvlc\\win-x64\\plugins\\visualization",
    "\\libvlc\\win-x64\\plugins\\services_discovery",
)


def q(tag: str) -> str:
    return f"{{{NS}}}{tag}"


def component_id(rel: str) -> str:
    digest = uuid.uuid5(uuid.NAMESPACE_URL, "vsp-desktop:" + rel.replace("\\", "/")).hex[:12]
    return "cmp" + digest


def file_id(rel: str) -> str:
    digest = uuid.uuid5(uuid.NAMESPACE_URL, "vsp-file:" + rel.replace("\\", "/")).hex[:12]
    return "fil" + digest


def dir_id(rel: str) -> str:
    digest = uuid.uuid5(uuid.NAMESPACE_URL, "vsp-dir:" + rel.replace("\\", "/")).hex[:10]
    return "dir" + digest


def guid_for(name: str) -> str:
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "vsp-guid:" + name)).upper()


def collect_files() -> list[Path]:
    files: list[Path] = []
    for path in PUBLISH.rglob("*"):
        if not path.is_file():
            continue
        rel = "\\" + str(path.relative_to(PUBLISH))
        if path.suffix.lower() in EXCLUDED_SUFFIXES:
            continue
        if any(part in rel for part in EXCLUDED_PARTS):
            continue
        rel_lower = rel.lower()
        if rel_lower in EXCLUDED_FILES:
            continue
        if any(rel_lower.startswith(prefix) for prefix in EXCLUDED_DIRS):
            continue
        files.append(path)
    return sorted(files, key=lambda p: str(p.relative_to(PUBLISH)).lower())


def add_tree(parent: ET.Element, files: list[Path]) -> list[str]:
    """Create a Directory tree mirroring publish/; return all component IDs."""
    nodes: dict[str, ET.Element] = {"": parent}
    component_ids: list[str] = []

    def node_for(rel_dir: str) -> ET.Element:
        if rel_dir in nodes:
            return nodes[rel_dir]
        parts = rel_dir.split("\\") if rel_dir else []
        parent_dir = node_for("\\".join(parts[:-1]))
        node = ET.SubElement(parent_dir, q("Directory"), {
            "Id": dir_id(rel_dir or "root"), "Name": parts[-1],
        })
        nodes[rel_dir] = node
        return node

    for path in files:
        rel = str(path.relative_to(PUBLISH))
        rel_dir = str(path.parent.relative_to(PUBLISH))
        rel_dir = "" if rel_dir == "." else rel_dir
        node = node_for(rel_dir)
        cid = component_id(rel)
        component_ids.append(cid)
        component = ET.SubElement(node, q("Component"), {
            "Id": cid, "Guid": guid_for(rel),
        })
        ET.SubElement(component, q("File"), {
            "Id": file_id(rel), "Source": str(path), "KeyPath": "yes",
        })
    return component_ids


def build_wxs(files: list[Path]) -> None:
    wix = ET.Element(q("Wix"))
    package = ET.SubElement(wix, q("Package"), {
        "Name": "全能工具箱", "Language": "2052", "Codepage": "936",
        "Manufacturer": "全能工具箱", "Version": VERSION,
        "UpgradeCode": UPGRADE_CODE, "ProductCode": "*", "Scope": "perMachine",
    })
    # 版本升级时自动卸载同 UpgradeCode 的旧版，避免 1.0.0 / 1.0.1 两个入口并存。
    # AllowSameVersionUpgrades：同版本号重新打包（版本号没来得及 +1）时也能覆盖安装，
    # 避免"已安装 1.1.7，新 1.1.7 装不上"的死循环。
    ET.SubElement(package, q("MajorUpgrade"), {
        "Schedule": "afterInstallValidate",
        "AllowSameVersionUpgrades": "yes",
        "DowngradeErrorMessage": "已安装更新版本的全能工具箱桌面端，无法降级安装。",
    })
    ET.SubElement(package, q("MediaTemplate"), {"EmbedCab": "yes", "CompressionLevel": "high"})
    ET.SubElement(package, q("Icon"), {
        "Id": "AppIcon", "SourceFile": str(HERE / "app.ico"),
    })
    ET.SubElement(package, q("Property"), {"Id": "ARPPRODUCTICON", "Value": "AppIcon"})
    # 之前用 WixUI_InstallDir：欢迎页 / 目录选择 / 确认 / 进度四五个窗口层层弹，
    # 在 125% 缩放的机器上窗口会跑到屏幕外，只剩任务栏能看到。
    # 改成 Minimal：只有一个居中的精简向导窗口；许可页换成自己的短文本，
    # 避免 WiX 自带的英文 Lorem ipsum 占位内容。
    ET.SubElement(package, f"{{{UI_NS}}}WixUI", {"Id": "WixUI_Minimal"})
    ET.SubElement(package, q("WixVariable"), {
        "Id": "WixUILicenseRtf", "Value": str(HERE / "license.rtf"),
    })
    ET.SubElement(package, q("Property"), {
        "Id": "WIXUI_EXITDIALOGOPTIONALTEXT",
        "Value": "全能工具箱已安装完成，可从桌面或开始菜单启动。",
    })

    feature = ET.SubElement(package, q("Feature"), {
        "Id": "Main", "Title": "全能工具箱", "Level": "1",
    })
    ET.SubElement(feature, q("ComponentGroupRef"), {"Id": "AppFiles"})

    ET.SubElement(package, q("StandardDirectory"), {"Id": "DesktopFolder"})
    ET.SubElement(package, q("StandardDirectory"), {"Id": "ProgramMenuFolder"})
    pf = ET.SubElement(package, q("StandardDirectory"), {"Id": "LocalAppDataFolder"})
    programs = ET.SubElement(pf, q("Directory"), {"Id": "LocalProgramsFolder", "Name": "Programs"})
    install = ET.SubElement(programs, q("Directory"), {"Id": "INSTALLFOLDER", "Name": "VSP解析"})
    component_ids = add_tree(install, files)

    # 安装目录里保留一份 app.ico，并把它写进卸载项的 DisplayIcon。
    # 只设置 ARPPRODUCTICON 时，Windows 11 的“已安装的应用”可能仍显示默认图标；
    # DisplayIcon 指向真实存在的 ico 文件，设置页和旧版控制面板都能取到。
    icon_comp = ET.SubElement(install, q("Component"), {
        "Id": "AppIconFile", "Guid": guid_for("app-icon-file"),
    })
    ET.SubElement(icon_comp, q("File"), {
        "Id": "filAppIcon", "Source": str(HERE / "app.ico"), "KeyPath": "yes",
    })
    ET.SubElement(icon_comp, q("RegistryValue"), {
        "Root": "HKLM",
        "Key": r"Software\Microsoft\Windows\CurrentVersion\Uninstall\[ProductCode]",
        "Name": "DisplayIcon", "Type": "string",
        "Value": "[INSTALLFOLDER]app.ico,0",
    })

    # 右键菜单 / 文件关联：HKCU 不需要管理员权限，命令行转交由 Program.ConsumeHandoff 处理。
    assoc = ET.SubElement(install, q("Component"), {
        "Id": "FileAssoc", "Guid": guid_for("file-assoc"),
    })
    prog = ET.SubElement(assoc, q("RegistryKey"), {
        "Root": "HKCU", "Key": r"Software\Classes\VSP.Media",
    })
    ET.SubElement(prog, q("RegistryValue"), {
        "Type": "string", "Value": "VSP 媒体文件", "KeyPath": "yes",
    })
    shell = ET.SubElement(prog, q("RegistryKey"), {"Key": r"shell\open\command"})
    ET.SubElement(shell, q("RegistryValue"), {
        "Type": "string",
        "Value": '"[INSTALLFOLDER]VSP.Desktop.exe" "%1"',
    })
    for ext in (".mp4", ".mkv", ".webm", ".flv", ".avi", ".mov", ".mp3", ".m4a",
                ".flac", ".wav", ".jpg", ".jpeg", ".png", ".webp", ".gif"):
        key = ET.SubElement(assoc, q("RegistryKey"), {
            "Root": "HKCU", "Key": rf"Software\Classes\{ext}",
        })
        ET.SubElement(key, q("RegistryValue"), {
            "Type": "string", "Value": "VSP.Media",
        })

    # vsp:// 协议 + 右键「用 VSP 解析」：浏览器扩展 / 书签小工具可把当前页直接交给桌面端。
    protocol_comp = ET.SubElement(install, q("Component"), {
        "Id": "ProtocolAndMenu", "Guid": guid_for("protocol-and-menu"),
    })
    vsp_proto = ET.SubElement(protocol_comp, q("RegistryKey"), {
        "Root": "HKCU", "Key": r"Software\Classes\vsp",
    })
    ET.SubElement(vsp_proto, q("RegistryValue"), {
        "Type": "string", "Value": "URL:VSP 解析协议", "KeyPath": "yes",
    })
    ET.SubElement(vsp_proto, q("RegistryValue"), {
        "Type": "string", "Name": "URL Protocol", "Value": "",
    })
    vsp_proto_cmd = ET.SubElement(vsp_proto, q("RegistryKey"), {"Key": r"shell\open\command"})
    ET.SubElement(vsp_proto_cmd, q("RegistryValue"), {
        "Type": "string", "Value": '"[INSTALLFOLDER]VSP.Desktop.exe" "%1"',
    })
    for menu_scope in (r"*\shell", r"Directory\shell"):
        menu_key = ET.SubElement(protocol_comp, q("RegistryKey"), {
            "Root": "HKCU", "Key": rf"Software\Classes\{menu_scope}\VSPParse",
        })
        ET.SubElement(menu_key, q("RegistryValue"), {
            "Type": "string", "Value": "用 VSP 解析",
        })
        ET.SubElement(menu_key, q("RegistryValue"), {
            "Type": "string", "Name": "Icon", "Value": r"[INSTALLFOLDER]app.ico",
        })
        menu_cmd = ET.SubElement(menu_key, q("RegistryKey"), {"Key": "command"})
        ET.SubElement(menu_cmd, q("RegistryValue"), {
            "Type": "string", "Value": '"[INSTALLFOLDER]VSP.Desktop.exe" "%1"',
        })

    shortcuts = ET.SubElement(install, q("Component"), {
        "Id": "Shortcuts", "Guid": guid_for("shortcuts"),
    })
    ET.SubElement(shortcuts, q("Shortcut"), {
        "Id": "DesktopShortcut", "Directory": "DesktopFolder", "Name": "全能工具箱",
        "Target": "[INSTALLFOLDER]VSP.Desktop.exe", "WorkingDirectory": "INSTALLFOLDER",
        "Icon": "AppIcon", "Description": "全能工具箱 · 解析 / 下载 / 互传 / 远控",
    })
    ET.SubElement(shortcuts, q("Shortcut"), {
        "Id": "StartMenuShortcut", "Directory": "ProgramMenuFolder", "Name": "全能工具箱",
        "Target": "[INSTALLFOLDER]VSP.Desktop.exe", "WorkingDirectory": "INSTALLFOLDER",
        "Icon": "AppIcon", "Description": "全能工具箱 · 解析 / 下载 / 互传 / 远控",
    })
    ET.SubElement(shortcuts, q("RegistryValue"), {
        "Root": "HKCU", "Key": r"Software\VSP\VSPDesktop", "Name": "Installed",
        "Type": "integer", "Value": "1", "KeyPath": "yes",
    })

    group = ET.SubElement(package, q("ComponentGroup"), {"Id": "AppFiles"})
    for cid in component_ids:
        ET.SubElement(group, q("ComponentRef"), {"Id": cid})
    ET.SubElement(group, q("ComponentRef"), {"Id": "Shortcuts"})
    ET.SubElement(group, q("ComponentRef"), {"Id": "FileAssoc"})
    ET.SubElement(group, q("ComponentRef"), {"Id": "ProtocolAndMenu"})
    ET.SubElement(group, q("ComponentRef"), {"Id": "AppIconFile"})

    ET.indent(wix, space="  ")
    WXS.write_text('<?xml version="1.0" encoding="utf-8"?>\n' +
                   ET.tostring(wix, encoding="unicode"), encoding="utf-8")


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as file:
        for chunk in iter(lambda: file.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def write_latest_json(msi: Path) -> None:
    """让更新索引始终与本次打包的 MSI 一致，避免手改版本/哈希漏项。"""
    # 版本说明跟着安装包一起发布，客户端「检查更新」弹窗直接读 notes 字段。
    notes_file = HERE / "release_notes.txt"
    notes = notes_file.read_text(encoding="utf-8").strip() if notes_file.exists() else ""
    data = {
        "platform": "desktop",
        "version": DESKTOP_VERSION,
        "msi": f"dist/{msi.name}",
        "size": msi.stat().st_size,
        "sha256": sha256_of(msi),
        "notes": notes,
        "mirrors": [
            f"https://gitee.com/tang-rongqiang/VSP/releases/download/{DESKTOP_TAG}/{msi.name}",
            f"https://github.com/tang536/VSP-/releases/download/{DESKTOP_TAG}/{msi.name}",
        ],
        "page": f"https://gitee.com/tang-rongqiang/VSP/releases/tag/{DESKTOP_TAG}",
    }
    index = OUT / "latest.json"
    index.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"[installer] updated {index} (sha256 {data['sha256']})")


def main() -> None:
    if not PUBLISH.exists() or not (PUBLISH / "VSP.Desktop.exe").exists():
        raise SystemExit(f"missing publish output: {PUBLISH}")
    if not (PUBLISH / "runtime" / "python" / "python.exe").exists():
        raise SystemExit(f"missing embedded python runtime in {PUBLISH}; run desktop/build.cmd first")
    if not WIX.exists():
        raise SystemExit(f"missing WiX tool: {WIX}")
    files = collect_files()
    print(f"[installer] {len(files)} files from {PUBLISH}")
    build_wxs(files)
    OUT.mkdir(parents=True, exist_ok=True)
    msi = OUT / f"Toolbox-Setup-v{DESKTOP_VERSION}.msi"
    cmd = [str(WIX), "build", str(WXS), "-arch", "x64",
           "-ext", "WixToolset.UI.wixext", "-o", str(msi)]
    print("[installer] " + " ".join(cmd))
    subprocess.run(cmd, check=True)
    print(f"[installer] {msi}  {msi.stat().st_size / 1024 / 1024:.1f} MB")
    write_latest_json(msi)


if __name__ == "__main__":
    main()
