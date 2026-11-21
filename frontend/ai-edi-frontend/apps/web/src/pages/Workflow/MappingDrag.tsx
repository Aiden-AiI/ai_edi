import { useState } from "react"
import type { ComponentProps, ReactNode } from "react"
import { createPortal } from "react-dom"
import { DndContext, DragOverlay, MouseSensor, TouchSensor, KeyboardSensor, useSensor, useSensors, useDraggable, useDroppable, pointerWithin, closestCenter } from "@dnd-kit/core"
import type { CollisionDetection } from "@dnd-kit/core"
import type { MappingNode } from "./mappingTree"
const collisions:CollisionDetection=args=>args.pointerCoordinates?pointerWithin(args):closestCenter(args)
export function MappingDrag({children,onConnect,onActive}:{children:ReactNode;onConnect:(source:MappingNode,target:MappingNode)=>void;onActive:(active:boolean)=>void}){
 const [active,setActive]=useState<MappingNode>()
 const sensors=useSensors(useSensor(MouseSensor,{activationConstraint:{distance:5}}),useSensor(TouchSensor,{activationConstraint:{delay:180,tolerance:8}}),useSensor(KeyboardSensor))
 function end(){setActive(undefined);onActive(false)}
 return <DndContext sensors={sensors} collisionDetection={collisions} autoScroll={{canScroll:e=>e.classList.contains("map-tree"),acceleration:4,threshold:{x:0.05,y:0.12}}} onDragStart={e=>{const node=e.active.data.current?.node as MappingNode;setActive(node);onActive(true)}} onDragCancel={end} onDragEnd={e=>{const source=e.active.data.current?.node as MappingNode,target=e.over?.data.current?.node as MappingNode;end();if(source&&target)onConnect(source,target)}} accessibility={{screenReaderInstructions:{draggable:"按空格开始拖拽，方向键选择目标，空格确认，Escape取消。也可依次点击来源和目标连接。"}}}>
 {children}
 {createPortal(<DragOverlay dropAnimation={null}>{active?<div className="map-drag-preview"><strong>{active.label}</strong><span>{active.children.length?"拖到目标对象数组，建立循环":active.value||"来源字段"}</span></div>:null}</DragOverlay>,document.body)}
 </DndContext>
}
export function MappingFieldButton({node,side,...props}:ComponentProps<"button">&{node:MappingNode;side:"source"|"target"}){
 const {setNodeRef,listeners,attributes,isDragging}=useDraggable({id:"source:"+node.id,data:{node},disabled:side!=="source"})
 return <button {...props} ref={side==="source"?setNodeRef:undefined} {...(side==="source"?attributes:{})} {...(side==="source"?listeners:{})} className={props.className+(side==="source"?" map-source-handle":"")+(isDragging?" map-source-dragging":"")}/>
}
export function MappingDropRow({node,side,rowRef,...props}:ComponentProps<"div">&{node:MappingNode;side:"source"|"target";rowRef:(el:HTMLDivElement|null)=>void}){
 const {setNodeRef,isOver,active}=useDroppable({id:"target:"+node.id,data:{node},disabled:side!=="target"})
 const source=active?.data.current?.node as MappingNode|undefined,valid=!!source&&(source.children.length>0?node.children.length>0:node.children.length===0)
 return <div {...props} ref={el=>{rowRef(el);if(side==="target")setNodeRef(el)}} className={props.className+(isOver?(valid?" map-drop-ready":" map-drop-invalid"):"")}/>
}
