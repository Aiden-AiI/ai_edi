import * as React from "react"
import { Input as InputPrimitive } from "@base-ui/react/input"
import { cn } from "cn"

function Input({ className, type, fileName, onChange, ...props }: React.ComponentProps<"input"> & { fileName?: string }) {
  const [selectedName, setSelectedName] = React.useState("")
  if (type === "file") {
    const displayName = selectedName || fileName || "选择文件"
    return (
      <label
        data-slot="input"
        className={cn(
          "relative flex h-9 w-full min-w-0 items-center justify-center overflow-hidden rounded-md border border-input bg-input/20 px-3 text-sm text-foreground transition-colors hover:bg-input/40 focus-within:border-ring focus-within:ring-2 focus-within:ring-ring/30 dark:bg-input/30",
          props.disabled && "pointer-events-none cursor-not-allowed opacity-50",
          props["aria-invalid"] && "border-destructive",
          className
        )}
        title={displayName}
      >
        <span aria-hidden="true" className="pointer-events-none block min-w-0 truncate text-center leading-normal">{displayName}</span>
        <input
          {...props}
          type="file"
          className="absolute inset-0 h-full w-full cursor-pointer opacity-0 disabled:cursor-not-allowed"
          onChange={event => {
            setSelectedName(Array.from(event.target.files || []).map(file => file.name).join("、"))
            onChange?.(event)
          }}
        />
      </label>
    )
  }
  return (
    <InputPrimitive
      type={type}
      data-slot="input"
      className={cn(
        "h-7 w-full min-w-0 rounded-md border border-input bg-input/20 px-2 py-0.5 text-sm transition-colors outline-none file:inline-flex file:h-6 file:border-0 file:bg-transparent file:text-xs/relaxed file:font-medium file:text-foreground placeholder:text-muted-foreground focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/30 disabled:pointer-events-none disabled:cursor-not-allowed disabled:opacity-50 aria-invalid:border-destructive aria-invalid:ring-2 aria-invalid:ring-destructive/20 md:text-xs/relaxed dark:bg-input/30 dark:aria-invalid:border-destructive/50 dark:aria-invalid:ring-destructive/40",
        className
      )}
      {...props}
      onChange={onChange}
    />
  )
}

export { Input }
