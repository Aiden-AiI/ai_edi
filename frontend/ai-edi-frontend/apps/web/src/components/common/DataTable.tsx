import { useState } from "react"
import {
  useReactTable,
  getCoreRowModel,
  getSortedRowModel,
  flexRender,
} from "@tanstack/react-table"
import type {
  ColumnDef,
  SortingState,
  VisibilityState,
} from "@tanstack/react-table"
import {
  Table,
  TableHeader,
  TableBody,
  TableRow,
  TableHead,
  TableCell,
} from "@workspace/ui/components/table"
import { Button } from "@workspace/ui/components/button"
import {
  DropdownMenu,
  DropdownMenuTrigger,
  DropdownMenuContent,
  DropdownMenuCheckboxItem,
} from "@workspace/ui/components/dropdown-menu"
import { Choice, Loading } from "./Controls"
export function DataTable<T>({
  rows,
  columns,
  loading = false,
  total = rows.length,
  hasMore,
  page = 1,
  size = 20,
  onPage,
  onSize,
  sortable = true,
  label = "数据列表",
  showLabel = true,
}: {
  rows: T[]
  columns: ColumnDef<T>[]
  loading?: boolean
  total?: number
  hasMore?: boolean
  page?: number
  size?: number
  onPage?: (p: number) => void
  onSize?: (s: number) => void
  sortable?: boolean
  label?: string
  showLabel?: boolean
}) {
  const [sorting, setSorting] = useState<SortingState>([]),
    [visibility, setVisibility] = useState<VisibilityState>({})
  // TanStack v8 deliberately owns mutable table state; this component is not compiled/memoized.
  // eslint-disable-next-line react-hooks/incompatible-library
  const table = useReactTable({
    data: rows,
    columns,
    getCoreRowModel: getCoreRowModel(),
    getSortedRowModel: sortable ? getSortedRowModel() : undefined,
    state: { sorting, columnVisibility: visibility },
    onSortingChange: setSorting,
    onColumnVisibilityChange: setVisibility,
    enableSorting: sortable,
  })
  const pages = Math.max(1, Math.ceil(total / size))
  return (
    <div>
      <div
        className={
          "table-toolbar" + (showLabel ? "" : " table-toolbar-compact")
        }
      >
        {showLabel && (
          <span className="muted">
            {label}
            {sortable ? " · 排序仅作用于当前页" : ""}
          </span>
        )}
        <DropdownMenu>
          <DropdownMenuTrigger render={<Button variant="outline" size="sm" />}>
            显示列
          </DropdownMenuTrigger>
          <DropdownMenuContent>
            {table
              .getAllLeafColumns()
              .filter((c) => c.getCanHide())
              .map((c) => (
                <DropdownMenuCheckboxItem
                  key={c.id}
                  checked={c.getIsVisible()}
                  onCheckedChange={(v) => c.toggleVisibility(v)}
                >
                  {typeof c.columnDef.header === "string"
                    ? c.columnDef.header
                    : c.id}
                </DropdownMenuCheckboxItem>
              ))}
          </DropdownMenuContent>
        </DropdownMenu>
      </div>
      {loading ? (
        <Loading />
      ) : (
        <div
          className="dense-table"
          role="region"
          aria-label={label}
          tabIndex={0}
        >
          <Table>
            <TableHeader>
              {table.getHeaderGroups().map((g) => (
                <TableRow key={g.id}>
                  {g.headers.map((h) => (
                    <TableHead
                      key={h.id}
                      className={h.column.id === "actions" ? "action-col" : ""}
                      aria-sort={
                        h.column.getIsSorted() === "asc"
                          ? "ascending"
                          : h.column.getIsSorted() === "desc"
                            ? "descending"
                            : h.column.getCanSort()
                              ? "none"
                              : undefined
                      }
                    >
                      {h.column.getCanSort() ? (
                        <button
                          className="sort-heading"
                          aria-label={
                            "按" +
                            (typeof h.column.columnDef.header === "string"
                              ? h.column.columnDef.header
                              : h.column.id) +
                            (h.column.getIsSorted() === "asc"
                              ? "降序排列"
                              : h.column.getIsSorted() === "desc"
                                ? "取消排序"
                                : "升序排列")
                          }
                          onClick={h.column.getToggleSortingHandler()}
                        >
                          {flexRender(
                            h.column.columnDef.header,
                            h.getContext()
                          )}
                          <svg viewBox="0 0 12 12" fill="none" stroke="currentColor" strokeWidth="1.2" aria-hidden="true">
                            {h.column.getIsSorted() === "asc" ? (
                              <path d="m3 7 3-3 3 3" />
                            ) : h.column.getIsSorted() === "desc" ? (
                              <path d="m3 5 3 3 3-3" />
                            ) : (
                              <path d="m3 4 3-3 3 3M3 8l3 3 3-3" />
                            )}
                          </svg>
                        </button>
                      ) : (
                        flexRender(h.column.columnDef.header, h.getContext())
                      )}
                    </TableHead>
                  ))}
                </TableRow>
              ))}
            </TableHeader>
            <TableBody>
              {table.getRowModel().rows.length ? (
                table.getRowModel().rows.map((r) => (
                  <TableRow key={r.id}>
                    {r.getVisibleCells().map((c) => (
                      <TableCell
                        key={c.id}
                        className={
                          c.column.id === "actions" ? "action-col" : ""
                        }
                      >
                        {flexRender(c.column.columnDef.cell, c.getContext())}
                      </TableCell>
                    ))}
                  </TableRow>
                ))
              ) : (
                <TableRow>
                  <TableCell
                    colSpan={table.getVisibleLeafColumns().length}
                    className="empty"
                  >
                    <div className="cp-empty-state">
                      <svg
                        width="22"
                        height="22"
                        viewBox="0 0 24 24"
                        fill="none"
                        stroke="currentColor"
                        strokeWidth="1.5"
                        strokeLinecap="round"
                        strokeLinejoin="round"
                        aria-hidden="true"
                      >
                        <rect x="3" y="4" width="18" height="16" rx="2" />
                        <path d="M3 10h18M9 15h6" />
                      </svg>
                      <strong>暂无符合条件的记录</strong>
                    </div>
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </div>
      )}
      {onPage && (
        <div className="pagination">
          <span>
            {hasMore === undefined
              ? `共 ${total} 条`
              : `本页 ${rows.length} 条`}
          </span>
          <Choice
            label="每页条数"
            value={String(size)}
            options={["5", "10", "20", "50"]}
            onChange={(v) => onSize?.(Number(v))}
          />
          <Button
            variant="outline"
            disabled={page <= 1 || loading}
            onClick={() => onPage(page - 1)}
          >
            上一页
          </Button>
          <span>
            {hasMore === undefined ? `${page} / ${pages}` : `第 ${page} 页`}
          </span>
          <Button
            variant="outline"
            disabled={
              (hasMore === undefined ? page >= pages : !hasMore) || loading
            }
            onClick={() => onPage(page + 1)}
          >
            下一页
          </Button>
        </div>
      )}
    </div>
  )
}
