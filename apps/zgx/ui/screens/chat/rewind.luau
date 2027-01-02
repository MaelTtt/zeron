-- Going back to an earlier message of the chat: what goes is said first, the files it can put back are listed and only put back when asked, then the message returns to the composer.

local ds = require("@ds")
local store = require("@app/screens/chat/store")
local shared = require("@app/screens/chat/shared")
local asks = require("@app/screens/chat/asks")
local locale = require("@ds/locale")

local M = {}

type File = { path: string, change: string }
type Asked = {
	chat: string,
	message: string,
	messages: number,
	files: { File }?,
	total: number,
	state: string?,
	beside: string?,
}

local open = ui.state("chat_rewind_open", false)
local asked = ui.state("chat_rewind_asked", nil :: Asked?)
local with_files = ui.state("chat_rewind_files", false)
local going = ui.state("chat_rewind_going", false)

local REFUSED: { [string]: string } = {
	stale = "chat.rewind.stale",
	working = "chat.rewind.working",
	gone = "chat.rewind.gone",
	beside = "chat.rewind.beside_now",
	offline = "chat.rewind.offline",
}
local function refused(err: any)
	local why = err and err.message
	ds.toast.show { title = locale.s(REFUSED[why or ""] or "chat.rewind.failed"), tone = "danger" }
end

function M.ask(chat: string, message: string)
	store.rewind_preview(chat, message):after(function(got: any)
		ui.batch(function()
			with_files:set(false)
			asked:set {
				chat = chat,
				message = message,
				messages = got.messages,
				files = got.files,
				total = got.total,
				state = got.state,
				beside = got.beside,
			}
			open:set(true)
		end)
	end, refused)
end

local function go()
	local now = asked:peek()
	if not now or going:peek() then
		return
	end
	local files = with_files:peek() and now.state ~= nil
	going:set(true)
	store.rewind(now.chat, now.message, if files then now.state else nil):after(function(got: any)
		ui.batch(function()
			going:set(false)
			open:set(false)
		end)
		if shared.showing() == now.chat then
			shared.lay { text = got.text, cargo = asks.chips_of(got.attachments), quotes = {} }
		end
		if files and got.left > 0 then
			ds.toast.show { title = locale.s("chat.rewind.files_left", { n = got.left }), tone = "warning" }
		elseif files then
			ds.toast.show { title = locale.s("chat.rewind.files_restored", { n = got.restored }), tone = "success" }
		end
	end, function(err: any)
		ui.batch(function()
			going:set(false)
			open:set(false)
		end)
		refused(err)
	end)
end

local CHANGES: { [string]: string } = {
	remove = "chat.rewind.change_remove",
	bring = "chat.rewind.change_bring",
	revert = "chat.rewind.change_revert",
}

local function quiet(words: any): Node
	return ui.text { words, literal = true, wrap = true, text_size = "$font.size.md", line_height = 20, color = "$text.secondary" }
end

local function files(): Node
	local now = asked:peek()
	if not now or not now.files then
		return quiet(locale.s("chat.rewind.files_unknown"))
	elseif now.total == 0 then
		return quiet(locale.s("chat.rewind.files_same"))
	elseif now.beside then
		return quiet(locale.s("chat.rewind.beside", { title = now.beside }))
	end
	local rows: { any } = { w_full = true, gap = "$space.1" }
	for _, file in now.files do
		table.insert(rows, ui.row {
			key = file.path,
			w_full = true,
			gap = "$space.3",
			items = "center",
			text_size = "$font.size.sm",
			ui.text { file.path, literal = true, truncate = true, grow = 1, min_w = 0, font = "$font.mono", color = "$text.primary" },
			ui.text { locale.s(CHANGES[file.change] or CHANGES.revert), shrink = 0, color = "$text.tertiary" },
		})
	end
	if now.total > #now.files then
		table.insert(rows, quiet(locale.s("chat.rewind.more_files", { n = now.total - #now.files })))
	end
	return ui.column {
		w_full = true,
		gap = "$space.3",
		ds.Checkbox {
			value = with_files,
			on_change = function(on: boolean)
				with_files:set(on)
			end,
			label = locale.s("chat.rewind.restore", { n = now.total }),
		},
		quiet(locale.s("chat.rewind.restore_note")),
		ui.scroll {
			w_full = true,
			max_h = 160,
			fade = { 12, 12 },
			fade_overflow = true,
			ui.column(rows),
		},
	}
end

function M.Dialog(): Node
	return ds.Dialog {
		open = open,
		title = locale.t("chat.rewind.title"),
		body = function(): string
			local now = asked:get()
			return if now then locale.s("chat.rewind.body", { n = now.messages }) else ""
		end,
		size = "md",
		tone = "danger",
		build = files,
		hold = function(): boolean
			return going:get()
		end,
		confirm = {
			label = locale.t("chat.rewind.confirm"),
			keep_open = true,
			busy = function(): boolean
				return going:get()
			end,
			on_click = go,
		},
	}
end

return M
