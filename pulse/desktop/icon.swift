import AppKit
let output=URL(fileURLWithPath:CommandLine.arguments[1],isDirectory:true)
for size in [16,32,128,256,512] {
    for scale in [1,2] {
        let pixels=size*scale
        let bitmap=NSBitmapImageRep(bitmapDataPlanes:nil,pixelsWide:pixels,pixelsHigh:pixels,bitsPerSample:8,samplesPerPixel:4,hasAlpha:true,isPlanar:false,colorSpaceName:.deviceRGB,bytesPerRow:0,bitsPerPixel:0)!
        NSGraphicsContext.saveGraphicsState()
        let context=NSGraphicsContext(bitmapImageRep:bitmap)!
        NSGraphicsContext.current=context
        context.cgContext.scaleBy(x:CGFloat(pixels)/1024,y:CGFloat(pixels)/1024)
        let frame=NSBezierPath(roundedRect:NSRect(x:90,y:90,width:844,height:844),xRadius:194,yRadius:194)
        NSGradient(starting:NSColor(red:0.12,green:0.26,blue:0.35,alpha:1),ending:NSColor(red:0.035,green:0.07,blue:0.13,alpha:1))!.draw(in:frame,angle:-90)
        let mint=NSColor(red:0.57,green:0.94,blue:0.83,alpha:1)
        mint.set()
        let moon=NSBezierPath()
        moon.move(to:NSPoint(x:481,y:788))
        moon.curve(to:NSPoint(x:786,y:442),controlPoint1:NSPoint(x:430,y:558),controlPoint2:NSPoint(x:620,y:420))
        moon.curve(to:NSPoint(x:225,y:500),controlPoint1:NSPoint(x:708,y:126),controlPoint2:NSPoint(x:239,y:151))
        moon.curve(to:NSPoint(x:481,y:788),controlPoint1:NSPoint(x:219,y:649),controlPoint2:NSPoint(x:334,y:780))
        moon.fill()
        let pulse=NSBezierPath()
        pulse.lineWidth=40; pulse.lineJoinStyle = .round; pulse.lineCapStyle = .round
        pulse.move(to:NSPoint(x:490,y:574))
        for (x,y) in [(561,574),(606,688),(662,488),(705,587),(808,587)] {pulse.line(to:NSPoint(x:x,y:y))}
        pulse.stroke()
        NSGraphicsContext.restoreGraphicsState()
        let name="icon_\(size)x\(size)"+(scale==2 ? "@2x" : "")+".png"
        try bitmap.representation(using:.png,properties:[:])!.write(to:output.appendingPathComponent(name))
    }
}
