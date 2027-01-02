local M = {}

export type Window = { label: string, used: number, resets: number? }
export type Login = { id: string, name: string, plan: string, error: string?, windows: { Window } }

local NAMES = { ["claude-code"] = "Claude", droid = "Factory Droid", codex = "Codex", cursor = "Cursor", grok = "Grok", devin = "Devin", antigravity = "Antigravity" }
local ORDER = { "claude-code", "droid", "codex", "cursor", "grok", "devin", "antigravity" }

function M.logins(device: { [string]: { any } }?): { Login }
	local out: { Login } = {}
	for _, harness in ORDER do
		for _, a in (device or {})[harness] or {} do
			if a.active and (#a.windows > 0 or a.error) then
				table.insert(out, { id = `{harness}:{a.id}`, name = NAMES[harness], plan = a.plan, error = a.error, windows = a.windows })
			end
		end
	end
	return out
end

-- The quick look: a login's two shortest windows, and how full its fullest is.
function M.brief(login: Login): { bars: { number }, fullest: number }
	local bars: { number }, fullest = {}, 0
	for i, w in login.windows do
		if i <= 2 then
			table.insert(bars, w.used)
		end
		fullest = math.max(fullest, w.used)
	end
	return { bars = bars, fullest = fullest }
end

function M.tone(used: number): "danger" | "warning" | "accent"
	return if used >= 0.95 then "danger" elseif used >= 0.8 then "warning" else "accent"
end

local MARKS = { ["claude-code"] = "claude", codex = "openai" }

function M.mark(login: Login): string
	local harness = string.match(login.id, "^[^:]+") or login.id
	return MARKS[harness] or harness
end

return M
