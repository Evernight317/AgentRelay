"""Executor service-provider interface and built-in implementations."""

from .base import ExecutionContext, Executor, ExecutorRegistry
from .demo import DemoExecutor
from .openai import OpenAIExecutor

__all__ = [
    "DemoExecutor",
    "ExecutionContext",
    "Executor",
    "ExecutorRegistry",
    "OpenAIExecutor",
]
