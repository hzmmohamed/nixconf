# kb, the knowledge base (github:hzmmohamed/kb, private): the `kb` CLI and
# `kb-learn`, the Learn page server (127.0.0.1:5175, env PORT). Install only:
# no unit, the owner starts `kb-learn` by hand when studying. The tutor runs
# the `claude` on PATH (env KB_CLAUDE overrides); kb's package leaves out the
# Agent SDK's bundled binaries on purpose.
#
# No launcher entry: kb-learn is a terminal-started local server, not a GUI
# app; open the printed URL in the browser.
{inputs, ...}: {
  flake.nixosModules.kb = {
    config,
    pkgs,
    ...
  }: let
    kb = inputs.kb.packages.${pkgs.stdenv.hostPlatform.system};
  in {
    home-manager.users.${config.preferences.user.name}.home.packages = [kb.kb kb.kb-learn];
  };
}
