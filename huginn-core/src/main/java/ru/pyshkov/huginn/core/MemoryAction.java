package ru.pyshkov.huginn.core;

/** Действие, записанное в журнал изменений памяти. */
public enum MemoryAction {
    CREATE,
    REPLACE,
    APPEND,
    IGNORE_STALE,
    CLEAR_WORKING
}
