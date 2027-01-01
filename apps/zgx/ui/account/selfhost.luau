-- Syncing through a server of your own instead of an account: `zeron link` in the app.

local ds = require("@ds")
local auth = require("@account/auth")

local M = {}

M.linked = ui.computed(function(): boolean
	return auth.env:get() == "selfhost"
end)

M.open = ui.state("selfhost_open", false)
local source = ui.state("selfhost_source", "")
local failure = ui.state("selfhost_failure", nil :: string?)
local refused = ui.state("selfhost_refused", "")
local busy = ui.state("selfhost_busy", false)

function M.ask()
	failure:set(nil)
	M.open:set(true)
end

local function link()
	local wanted = string.match(source:peek(), "^%s*(.-)%s*$") or ""
	if busy:peek() or wanted == "" then
		return
	end
	busy:set(true)
	failure:set(nil)
	local tried = source:peek()
	ui.call("account.link", wanted):after(function() end, function(err: any)
		busy:set(false)
		refused:set(tried)
		failure:set(err.message)
	end)
end

function M.unlink()
	if busy:peek() then
		return
	end
	busy:set(true)
	ui.call("account.unlink"):after(function() end, function()
		busy:set(false)
	end)
end

function M.dialog(): Node
	return ds.Dialog {
		open = M.open,
		title = ui.t("account.selfhost.title"),
		body = ui.t("account.selfhost.body"),
		size = "md",
		hold = function(): boolean
			return busy:get()
		end,
		confirm = {
			label = ui.t("account.selfhost.confirm"),
			keep_open = true,
			on_click = link,
			busy = function(): boolean
				return busy:get()
			end,
			disabled = function(): boolean
				return not string.match(source:get(), "%S")
			end,
		},
		ds.TextField {
			value = source,
			name = ui.t("account.selfhost.field"),
			placeholder = "user@host",
			w_full = true,
			autofocus = true,
			error = function(): string?
				return if source:get() == refused:get() then failure:get() else nil
			end,
			on_commit = link,
		},
	}
end

return M
