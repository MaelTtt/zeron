local usage = require("../screens/shell/usage_policy")

test("plan usage lists the logins in use, Claude first", function()
	local logins = usage.logins {
		droid = { { id = "d", plan = "", active = true, windows = { { label = "Month", used = 0.56, resets = 1 } } } },
		["claude-code"] = {
			{ id = "old", plan = "Pro", active = false, windows = { { label = "Week", used = 1 } } },
			{ id = "now", plan = "Max", active = true, windows = { { label = "Session", used = 0.4 } } },
		},
		codex = { { id = "c", plan = "", active = true, windows = {} } },
	}
	assert(#logins == 2)
	assert(logins[1].id == "claude-code:now" and logins[1].plan == "Max")
	assert(logins[2].name == "Factory Droid" and logins[2].windows[1].used == 0.56)
	assert(#usage.logins(nil) == 0)
end)

test("the quick look shows the two shortest windows and minds the fullest", function()
	local login = usage.logins({
		droid = {
			{
				id = "d",
				plan = "",
				active = true,
				windows = { { label = "Session", used = 0.1 }, { label = "Week", used = 0.3 }, { label = "Month", used = 0.97 } },
			},
		},
	})[1]
	local brief = usage.brief(login)
	assert(#brief.bars == 2 and brief.bars[1] == 0.1 and brief.bars[2] == 0.3)
	assert(usage.tone(brief.fullest) == "danger" and usage.tone(0.8) == "warning" and usage.tone(0.5) == "accent")
	assert(usage.mark(login) == "droid")
end)

test("plan usage says why a login can't be read", function()
	local logins = usage.logins { droid = { { id = "d", plan = "", active = true, windows = {}, error = "Session expired" } } }
	assert(logins[1].error == "Session expired")
end)
