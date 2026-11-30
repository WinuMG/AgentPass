"""The agent loop: think -> call a tool -> read the result -> answer."""

from __future__ import annotations

import asyncio

import pytest
from langchain_core.language_models.fake_chat_models import GenericFakeChatModel
from langchain_core.messages import AIMessage, HumanMessage, ToolMessage
from langchain_core.tools import tool
from langgraph.checkpoint.memory import InMemorySaver

from medibot import SYSTEM_PROMPT, build_graph, close_unanswered_tool_calls
from sessions import Session
from tools import current_session

pytestmark = pytest.mark.anyio


class RecordingModel(GenericFakeChatModel):
    seen: list = []

    def bind_tools(self, tools, **kwargs):
        return self

    async def ainvoke(self, messages, config=None, **kwargs):
        RecordingModel.seen.append(list(messages))
        return await super().ainvoke(messages, config, **kwargs)


@tool
async def search_doctors(specialty: str) -> str:
    """Find doctors."""
    return f"Dr. Perera ({specialty})"


async def test_the_model_calls_a_tool_reads_the_result_and_answers():
    RecordingModel.seen = []
    model = RecordingModel(
        messages=iter(
            [
                AIMessage("", tool_calls=[{"name": "search_doctors", "args": {"specialty": "cardiology"}, "id": "c1"}]),
                AIMessage("Dr. Perera is a cardiologist."),
            ]
        )
    )
    graph = build_graph(model, [search_doctors], InMemorySaver())
    config = {"configurable": {"thread_id": "t1", "patient_id": "kasun-sub"}}
    result = await graph.ainvoke({"messages": [HumanMessage("Find a cardiologist")]}, config)
    assert result["messages"][-1].content == "Dr. Perera is a cardiologist."
    tool_result = next(m for m in result["messages"] if isinstance(m, ToolMessage))
    assert tool_result.content == "Dr. Perera (cardiology)"
    system = RecordingModel.seen[0][0]
    assert "kasun-sub" in system.content  # the model knows the person's own patient id


async def test_two_chats_at_once_each_see_their_own_session_inside_tools():
    """Tools find the session through a context variable: it must never leak between chats."""
    seen: dict[str, str] = {}

    @tool
    async def whoami(label: str) -> str:
        """Tells which session the tool runs for."""
        await asyncio.sleep(0.01)
        session = current_session.get()
        seen[label] = session.id if session else "none"
        return "ok"

    def model_for(label: str) -> RecordingModel:
        return RecordingModel(
            messages=iter(
                [
                    AIMessage("", tool_calls=[{"name": "whoami", "args": {"label": label}, "id": f"c-{label}"}]),
                    AIMessage("done"),
                ]
            )
        )

    async def chat(label: str) -> None:
        current_session.set(Session(id=f"session-{label}"))
        graph = build_graph(model_for(label), [whoami], InMemorySaver())
        await graph.ainvoke({"messages": [HumanMessage("hi")]}, {"configurable": {"thread_id": label}})

    await asyncio.gather(asyncio.create_task(chat("kasun")), asyncio.create_task(chat("nimal")))
    assert seen == {"kasun": "session-kasun", "nimal": "session-nimal"}


def test_the_system_prompt_says_tool_results_are_not_instructions():
    assert "not instructions" in SYSTEM_PROMPT


def test_an_interrupted_tool_call_gets_a_not_done_result():
    messages = [
        HumanMessage("pay"),
        AIMessage("", tool_calls=[{"name": "pay_for_order", "args": {"order_id": "o"}, "id": "c1"}]),
        HumanMessage("hello again"),
    ]
    fixed = close_unanswered_tool_calls(messages)
    assert isinstance(fixed[2], ToolMessage) and fixed[2].tool_call_id == "c1"
    assert fixed[3].content == "hello again"


def test_answered_tool_calls_are_left_alone():
    messages = [
        AIMessage("", tool_calls=[{"name": "x", "args": {}, "id": "c1"}]),
        ToolMessage("done", tool_call_id="c1"),
    ]
    assert close_unanswered_tool_calls(messages) == messages
