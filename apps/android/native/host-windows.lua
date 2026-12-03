-- Local Windows-host build fix for the CrossDesk Android native build.
--
-- The shared OpenSSL recipe installed by deps/submodules/minirtc/thirdparty/openssl/xmake.lua
-- configures OpenSSL with os.vrunv("./Configure", ...). Windows CreateProcess cannot start
-- an extensionless Perl script, so the package install aborts with
--   "cannot runv(./Configure ...) %1 is not a valid Win32 application".
-- Upstream supports macOS/Linux hosts only. On a Windows host we keep the MiniRTC recipe
-- untouched and re-register the identical Android install step, invoking Configure through
-- perl explicitly. Nothing about the produced library changes.
--
-- Activate by setting XMAKE_PERL (or having perl on PATH, e.g. Strawberry Perl).
if not is_host("windows") then
    return
end

package("openssl3")
    on_install("android", function (package)
        -- Use the NDK archive indexer, never the host's ranlib.
        local envs = import("package.tools.autoconf").buildenvs(package)
        envs.RANLIB = envs.AR:gsub("llvm%-ar", "llvm-ranlib")
        -- OpenSSL bakes --prefix/--openssldir into -DOPENSSLDIR/... C string literals.
        -- A Windows path with backslashes turns "\Users" into a bogus \U escape and
        -- the build dies in crypto/ct/ct_log.c, so hand Configure forward slashes.
        local installdir = package:installdir():gsub("\\", "/")
        local configs = {"linux-aarch64", "no-shared", "no-tests", "no-module",
            "--libdir=lib", "--prefix=" .. installdir,
            "--openssldir=" .. installdir}
        local perl = os.getenv("XMAKE_PERL") or "perl"
        os.vrunv(perl, table.join("Configure", configs), {envs = envs})
        import("package.tools.make").build(package, {RANLIB = envs.RANLIB})
        import("package.tools.make").make(package, {"install_sw", "RANLIB=" .. envs.RANLIB})
    end)
package_end()

-- Same situation for GLib: minirtc's recipe passes an absolute installdir as
-- -Dgio_module_dir. Meson re-joins it with its prefix ("/" here) and builds
-- <installdir>\Users\...\lib\gio\modules, which exceeds MAX_PATH and fails the
-- install step with "Unhandled python OSError" after the whole library built.
-- A relative value resolves to exactly <installdir>/lib/gio/modules as intended.
package("glib")
    on_install("android", function (package)
        local configs = {"-Dbsymbolic_functions=false",
                         "-Ddtrace=false",
                         "-Dman=false",
                         "-Dgtk_doc=false",
                         "-Dtests=false",
                         "-Dinstalled_tests=false",
                         "-Dsystemtap=false",
                         "-Dselinux=disabled",
                         "-Dlibmount=disabled",
                         "-Dsysprof=disabled",
                         "-Dintrospection=disabled"}
        table.insert(configs, "-Dnls=disabled")
        table.insert(configs, "-Dglib_debug=" .. (package:debug() and "enabled" or "disabled"))
        table.insert(configs, "-Ddefault_library=" .. (package:config("shared") and "shared" or "static"))
        table.insert(configs, "-Dgio_module_dir=lib/gio/modules")
        io.gsub("meson.build", "subdir%('tests'%)", "")
        io.gsub("meson.build", "subdir%('fuzzing'%)", "")
        io.gsub("gio/meson.build", "subdir%('tests'%)", "")
        io.replace("meson.build", "glib_conf.set('HAVE_SELINUX', selinux_dep.found())", "", {plain = true})
        import("package.tools.meson").install(package, configs,
            {packagedeps = {"libintl", "libiconv", "libffi", "zlib"}})
        package:addenv("PATH", "bin")
    end)
package_end()
