# Kwuo shell integration (bash 4.4+). Load with: KWUO_NONCE=x bash --rcfile kwuo.bash
[ -f ~/.bashrc ] && . ~/.bashrc
__kw_n=$KWUO_NONCE; unset KWUO_NONCE
__kw_e=x; __kw_ran=0
__kw_mark() { printf '\033]133;%s;k=%s\007' "$1" "$__kw_n"; }
__kw_data() { printf '\033]7777;%s;%s;%s\007' "$__kw_n" "$1" "$(printf %s "$2" | base64 | tr -d '\n')"; }
__kw_cmd() { __kw_data cmd "$(HISTTIMEFORMAT= history 1 | sed 's/^ *[0-9]*\*\{0,1\} *//')"; }
__kw_pre() {
  local s=$?
  [ "$__kw_ran" = 1 ] && __kw_mark "D;$s"
  __kw_ran=0
  __kw_data cwd "$PWD"; __kw_data env "$(export -p)"; __kw_mark A
  return $s
}
PROMPT_COMMAND="__kw_pre${PROMPT_COMMAND:+;$PROMPT_COMMAND}"
PS1="$PS1"'\[$(__kw_mark B)\]'
# The offset expression sets __kw_ran in this shell; $(...) alone would run in a subshell.
PS0='${__kw_e:$((__kw_ran=1,0)):0}$(__kw_cmd)$(__kw_mark C)'
